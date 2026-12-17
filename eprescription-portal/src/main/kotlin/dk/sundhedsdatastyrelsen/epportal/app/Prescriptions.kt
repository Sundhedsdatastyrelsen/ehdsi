package dk.sundhedsdatastyrelsen.epportal.app

import dk.sundhedsdatastyrelsen.epportal.cdadisplay.CdaDisplayTransformer
import dk.sundhedsdatastyrelsen.epportal.log
import dk.sundhedsdatastyrelsen.epportal.prescriptions.PrescriptionDocumentClient
import dk.sundhedsdatastyrelsen.epportal.prescriptions.PrescriptionListClient
import dk.sundhedsdatastyrelsen.epportal.utils.PublicException
import io.javalin.http.Context
import io.javalin.http.HttpStatus
import io.javalin.http.NotFoundResponse
import io.javalin.router.JavalinDefaultRoutingApi
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale

object Prescriptions {
    /**
     * Registers the list of a patient's prescriptions, for a patient found with [FindPatient], and the page that shows
     * a prescription.
     *
     * The prescription is rendered by the CDA display tool in an iframe, which keeps the display tool's stylesheet
     * apart from the portal's and lets the browser sandbox it.
     */
    fun registerRoutes(
        routes: JavalinDefaultRoutingApi,
        auth: AuthProvider,
        prescriptionList: PrescriptionListClient,
        documents: PrescriptionDocumentClient,
        cdaDisplay: CdaDisplayTransformer,
        /** Shows the dispensation panel next to the prescription, and serves its fragments, see [Dispensations]. */
        dispensation: Dispensations.Fragments? = null,
    ) {
        val handlers = Handlers(auth, prescriptionList, documents, cdaDisplay, dispensation != null)
        // Responses contain patient data and should not be cached
        routes.before("/prescriptions*") { ctx -> ctx.header("Cache-Control", "no-store") }
        routes.get("/prescriptions", withHtmxFragments(handlers::list, "list" to handlers::listTable))
        routes.get(
            "/prescriptions/{documentId}",
            withHtmxFragments(handlers::show, *dispensation?.get.orEmpty().toTypedArray()),
        )
        if (dispensation != null) {
            routes.post("/prescriptions/{documentId}", withHtmxFragments(null, *dispensation.post.toTypedArray()))
        }
        routes.get("/prescriptions/{documentId}/display", handlers::display)
    }

    private class Handlers(
        private val auth: AuthProvider,
        private val prescriptionList: PrescriptionListClient,
        private val documents: PrescriptionDocumentClient,
        private val cdaDisplay: CdaDisplayTransformer,
        private val dispensationEnabled: Boolean,
    ) {
        private val utcDateTimeFormatter: DateTimeFormatter = DateTimeFormatter.ISO_INSTANT

        private val prettyDateFormatter: DateTimeFormatter =
            DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(Locale.of("da", "DK"))

        /** Full page with the patient's id, loading the list itself with [listTable]. */
        fun list(ctx: Context) {
            val principal = auth.current(ctx)
            if (principal == null) {
                ctx.redirect("/?error=not-authorized", HttpStatus.SEE_OTHER)
                return
            }

            try {
                val patientRef = ctx.queryParam("patient-ref")?.ifEmpty { null }
                    ?: throw PublicException("Invalid patient reference.")

                val patientDemographics = PatientRefs.resolve(ctx, principal, patientRef)
                    ?: throw PublicException("Could not locate patient session, please search again.")

                // TODO what if there are more ids?
                val patientId = patientDemographics.patientIds.first()

                ctx.render(
                    "prescriptions/index.ftlh",
                    mapOf("patientId" to patientId.extension, "patientRef" to patientRef),
                )
            } catch (e: Exception) {
                logListError(e)
                ctx.render("error-page.ftlh", mapOf("error" to if (e is PublicException) e.message else null))
            }
        }

        /** htmx fragment: the table of the patient's prescriptions, see prescriptions/list.ftlh. */
        fun listTable(ctx: Context) {
            val principal = auth.require(ctx)

            try {
                val patientRef = ctx.queryParam("patient-ref")?.ifEmpty { null }
                    ?: throw PublicException("Invalid patient reference.")

                val patientDemographics = PatientRefs.resolve(ctx, principal, patientRef)
                    ?: throw PublicException("Could not locate patient session, please search again.")

                // TODO what if there are more ids?
                val patientId = patientDemographics.patientIds.first()

                val prescriptions = prescriptionList.listDocuments(patientDemographics.countryCode, patientId)
                val dataModel = mapOf(
                    "patientRef" to patientRef,
                    "prescriptions" to prescriptions.map {
                        mapOf(
                            "effectiveTimeUtc" to it.l3.effectiveTime?.atZone(ZoneId.of("UTC"))
                                ?.format(utcDateTimeFormatter),
                            "prettyDate" to it.l3.effectiveTime?.atZone(ZoneId.of("UTC"))?.format(prettyDateFormatter),
                            "authorName" to it.l3.authorName,
                            "title" to it.l3.title,
                            // Dunno where this is supposed to come from yet, or if it's even relevant.
                            // I took it from the metadata we send in national-connector.
                            //"productCode" to it.l3?.productCode,
                            // Description is the product name, even though it doesn't sound like it.
                            "productName" to it.l3.description,
                            "atcCode" to it.l3.atcCode,
                            "atcName" to it.l3.atcName,
                            "doseFormCode" to it.l3.doseFormCode,
                            "doseFormName" to it.l3.doseFormName,
                            "strength" to it.l3.strength,
                            "substitution" to it.l3.substitution?.let(::substitutionLabel),
                            "dispensable" to it.l3.dispensable,
                            "l3DocumentId" to it.l3.documentUniqueId,
                            "l1DocumentId" to it.l1.documentUniqueId,
                            "homeCommunityId" to it.l3.homeCommunityId,
                            "repositoryUniqueId" to it.l3.repositoryUniqueId
                        )
                    },
                )

                ctx.render("prescriptions/list.ftlh", dataModel)
            } catch (e: Exception) {
                logListError(e)
                ctx.render("prescriptions/list.ftlh", mapOf("error" to if (e is PublicException) e.message else null))
            }
        }

        private fun logListError(e: Exception) {
            if (e is PublicException) {
                log.warn("Public error while listing prescriptions", e)
            } else {
                log.error("Unexpected error while listing prescriptions", e)
            }
        }

        /** Danish label for an HL7 ActSubstanceAdminSubstitutionCode */
        // TODO: Check which substitution codes eHDSI actually uses.
        private fun substitutionLabel(code: String): String = when (code) {
            "N" -> "Nej"
            "G" -> "Ja, generisk"
            else -> code
        }

        /** Full page with the portal's layout, framing [display]. */
        fun show(ctx: Context) {
            val principal = auth.current(ctx)
            if (principal == null) {
                ctx.redirect("/?error=not-authorized", HttpStatus.SEE_OTHER)
                return
            }

            val patientRef = ctx.queryParam("patient-ref")
            val homeCommunityId = ctx.queryParam("home-community-id")
            val repositoryUniqueId = ctx.queryParam("repository-unique-id")

            if (patientRef == null || homeCommunityId == null || repositoryUniqueId == null) {
                ctx.render("error-page.ftlh", mapOf("error" to "Der er sket en fejl. Prøv igen."))
                return
            }

            ctx.render(
                "prescriptions/show.ftlh",
                mapOf(
                    "documentId" to ctx.pathParam("documentId"),
                    "patientRef" to patientRef,
                    "homeCommunityId" to homeCommunityId,
                    "repositoryUniqueId" to repositoryUniqueId,
                    "dispensationEnabled" to dispensationEnabled,
                ),
            )
        }

        /** The prescription rendered by the CDA display tool, a complete HTML document for the iframe. */
        fun display(ctx: Context) {
            val principal = auth.require(ctx)
            val cda = retrieveDocument(ctx, principal, documents)

            // Content security policy: tell the browser not to allow any network requests from the rendered html, and
            // only to display the html on the same origin as the rest of the portal.
            ctx.header(
                "Content-Security-Policy",
                "default-src 'none'; style-src 'unsafe-inline'; img-src data:; frame-ancestors 'self'; form-action 'none'"
            )
            ctx.html(cdaDisplay.toHtml(cda))
        }
    }

    /**
     * The prescription document of a request: the `documentId` path parameter, and the query parameters `patient-ref`,
     * `home-community-id` and `repository-unique-id` that say where it is. Throws [NotFoundResponse] if any is missing,
     * the patient ref isn't the user's, or there is no such document.
     */
    fun retrieveDocument(ctx: Context, principal: Principal, documents: PrescriptionDocumentClient): String {
        val patientRef = ctx.queryParam("patient-ref")?.ifEmpty { null }
        val homeCommunityId = ctx.queryParam("home-community-id")
        val repositoryUniqueId = ctx.queryParam("repository-unique-id")

        if (patientRef == null || homeCommunityId == null || repositoryUniqueId == null) {
            throw NotFoundResponse("Prescription not found")
        }

        val patientDemographics = PatientRefs.resolve(ctx, principal, patientRef)
            ?: throw NotFoundResponse("Could not locate patient session, please search again.")

        return documents.retrieveDocument(
            PrescriptionDocumentClient.Params(
                patientDemographics.countryCode,
                patientDemographics.patientIds.first(),
                homeCommunityId,
                repositoryUniqueId,
                ctx.pathParam("documentId"),
            )
        ) ?: throw NotFoundResponse("Prescription not found")
    }
}
