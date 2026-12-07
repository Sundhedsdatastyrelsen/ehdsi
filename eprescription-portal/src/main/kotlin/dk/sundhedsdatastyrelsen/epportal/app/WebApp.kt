package dk.sundhedsdatastyrelsen.epportal.app

import dk.sundhedsdatastyrelsen.epportal.cdadisplay.CdaDisplayTransformer
import dk.sundhedsdatastyrelsen.epportal.ism.SearchMaskRepository
import dk.sundhedsdatastyrelsen.epportal.logger
import dk.sundhedsdatastyrelsen.epportal.openncp.OpenNcpClient
import dk.sundhedsdatastyrelsen.epportal.patient.DummyPatientSearchClient
import dk.sundhedsdatastyrelsen.epportal.patient.PatientSearchClient
import dk.sundhedsdatastyrelsen.epportal.prescriptions.DummyPrescriptionDocumentClient
import dk.sundhedsdatastyrelsen.epportal.prescriptions.DummyPrescriptionListClient
import dk.sundhedsdatastyrelsen.epportal.prescriptions.PrescriptionDocumentClient
import dk.sundhedsdatastyrelsen.epportal.prescriptions.PrescriptionListClient
import dk.sundhedsdatastyrelsen.epportal.requestLogger
import freemarker.template.Configuration
import freemarker.template.TemplateExceptionHandler
import io.javalin.Javalin
import io.javalin.http.Context
import io.javalin.http.ForbiddenResponse
import io.javalin.http.UnauthorizedResponse
import io.javalin.http.staticfiles.Location
import io.javalin.json.JavalinJackson
import io.javalin.rendering.template.JavalinFreemarker
import org.eclipse.jetty.http.HttpCookie
import java.io.File
import java.net.URI
import kotlin.time.Clock
import dk.sundhedsdatastyrelsen.epportal.Config as AppConfig

/**
 * Initialize FreeMarker template engine
 */
private fun createTemplateEngine(hotReloading: Boolean): Configuration {
    val configuration = Configuration(Configuration.VERSION_2_3_32).apply {
        if (hotReloading) {
            // Enable hot-reloading of templates
            setDirectoryForTemplateLoading(File("src/main/resources/templates"))
            templateUpdateDelayMilliseconds = 0
        } else {
            setClassLoaderForTemplateLoading(this::class.java.classLoader, "/templates")
        }
        defaultEncoding = "UTF-8"
        // For ?url, which escapes path segments in links
        urlEscapingCharset = "UTF-8"
        templateExceptionHandler = TemplateExceptionHandler.RETHROW_HANDLER
        logTemplateExceptions = false
    }

    return configuration
}

private val safeMethods = setOf("GET", "HEAD", "OPTIONS")

/**
 * CSRF protection: rejects state-changing requests that a browser marks as coming from another origin, so another
 * site can't make a logged-in user's browser submit to us. Modern browsers send Sec-Fetch-Site; older ones are
 * checked on Origin instead. Requests with neither header don't come from a browser, so they are let through.
 *
 * A future SAML assertion consumer endpoint receives a cross-site POST from the IdP and must be exempted.
 */
private fun rejectCrossOriginRequests(ctx: Context) {
    if (ctx.method().name in safeMethods) return
    val secFetchSite = ctx.header("Sec-Fetch-Site")
    val origin = ctx.header("Origin")
    val crossOrigin = when {
        secFetchSite != null -> secFetchSite != "same-origin" && secFetchSite != "none"
        origin != null -> runCatching { URI(origin).authority }.getOrNull() != ctx.host()
        else -> false
    }
    if (crossOrigin) throw ForbiddenResponse("Cross-origin request rejected")
}

object WebApp {
    fun createApp(
        webAppConfig: Config,
        auth: AuthProvider,
        searchMasks: SearchMaskRepository,
        patientSearch: PatientSearchClient,
        prescriptionList: PrescriptionListClient,
        prescriptionDocuments: PrescriptionDocumentClient,
        cdaDisplay: CdaDisplayTransformer,
        clock: Clock,
        /** Dispensing on prescriptions. If absent, prescriptions can only be viewed. */
        dispensations: Dispensations.Services? = null,
    ): Javalin {
        val hotReloading = webAppConfig.hotReloading
        if (hotReloading) {
            log.warn("Hot-reloading of templates and static files from src/main/resources is enabled.")
        }
        val app = Javalin.create { config ->
            config.startup.showJavalinBanner = false
            val renderer = JavalinFreemarker(createTemplateEngine(hotReloading))
            // Add the principal to every model, since the pages render differently when you're logged in.
            config.fileRenderer { filePath, model, ctx ->
                renderer.render(
                    filePath, mapOf("principal" to auth.current(ctx)) + model, ctx
                )
            }
            config.staticFiles.add { staticFiles ->
                staticFiles.hostedPath = "/"
                if (hotReloading) {
                    // Enable hot-reloading of static files
                    staticFiles.directory = "src/main/resources/public"
                    staticFiles.location = Location.EXTERNAL
                } else {
                    staticFiles.directory = "/public"
                    staticFiles.location = Location.CLASSPATH
                }
            }
            config.jsonMapper(JavalinJackson())

            config.jetty.modifyServletContextHandler { handler ->
                // Enable sessions
                handler.sessionHandler.maxInactiveInterval = 30 * 60 // 30 minutes in seconds
                // Defence in depth against CSRF, see rejectCrossOriginRequests for the main protection
                handler.sessionHandler.sameSite = HttpCookie.SameSite.LAX

                auth.install(handler) // SAML adds its filters/servlet; LocalAuth no-op
            }

            PatientRefs.setup(config)

            config.requestLogger.http(requestLogger(log))

            config.routes.before(::rejectCrossOriginRequests)

            // htmx swaps error responses into the page too, so a fragment request from an expired session would
            // replace part of the page with the 401 body. HX-Redirect makes htmx navigate to the login page instead.
            config.routes.exception(UnauthorizedResponse::class.java) { e, ctx ->
                if (ctx.header("HX-Request") == "true") {
                    ctx.header("HX-Redirect", "/?error=not-authorized")
                }
                ctx.status(e.status).result(e.message.orEmpty())
            }

            auth.registerRoutes(config.routes)
            FindPatient.registerRoutes(config.routes, auth, searchMasks, patientSearch, clock)
            val dispensationFragments = dispensations?.let {
                Dispensations.registerRoutes(config.routes, auth, prescriptionDocuments, it, clock)
            }
            Prescriptions.registerRoutes(
                config.routes, auth, prescriptionList, prescriptionDocuments, cdaDisplay, dispensationFragments,
            )

            // Serve the main index page (static)
            config.routes.get("/") { ctx ->
                ctx.render(
                    "frontpage.ftlh", mapOf("error" to ctx.queryParam("error"))
                )
            }
        }

        return app
    }

    data class Config(
        val port: Int,
        /** Hot-reloads templates and static files from src/main/resources. Only works when run from the project dir. */
        val hotReloading: Boolean = false,
    )

    fun startServer(config: AppConfig) {
        val searchMasks = SearchMaskRepository.load(config.findPatient)
        val ncp = config.openncp?.let {
            log.info("Using OpenNCP client connector at {}", it.endpoint)
            OpenNcpClient.create(it)
        }
        if (ncp == null) {
            log.warn("OpenNCP is not configured. Portal shows dummy data")
        }
        val app = createApp(
            config.webApp,
            config.auth.provider(),
            searchMasks = searchMasks,
            patientSearch = ncp ?: DummyPatientSearchClient(),
            prescriptionList = ncp ?: DummyPrescriptionListClient(),
            prescriptionDocuments = ncp ?: DummyPrescriptionDocumentClient(),
            cdaDisplay = CdaDisplayTransformer(config.cdaDisplay),
            clock = Clock.System,
            dispensations = config.dispensation?.let(Dispensations::services),
        )
        if (config.dispensation == null) {
            log.warn("Dispensation is not configured. Prescriptions can only be viewed")
        }
        app.start(config.webApp.port)
    }

    val log = logger()
}
