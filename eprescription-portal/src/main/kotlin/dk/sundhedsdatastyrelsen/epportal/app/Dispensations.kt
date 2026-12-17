package dk.sundhedsdatastyrelsen.epportal.app

import dk.sundhedsdatastyrelsen.epportal.dispensation.Dispensation
import dk.sundhedsdatastyrelsen.epportal.dispensation.DispensationCda
import dk.sundhedsdatastyrelsen.epportal.dispensation.DispensationClient
import dk.sundhedsdatastyrelsen.epportal.dispensation.DispensationRepository
import dk.sundhedsdatastyrelsen.epportal.dispensation.DispensationState
import dk.sundhedsdatastyrelsen.epportal.dispensation.DummyDispensationClient
import dk.sundhedsdatastyrelsen.epportal.dispensation.Pharmacy
import dk.sundhedsdatastyrelsen.epportal.dispensation.PrescribedItem
import dk.sundhedsdatastyrelsen.epportal.dispensation.StoredDispensation
import dk.sundhedsdatastyrelsen.epportal.dispensation.SubmitResult
import dk.sundhedsdatastyrelsen.epportal.lms.LmsDatabase
import dk.sundhedsdatastyrelsen.epportal.lms.LmsPackage
import dk.sundhedsdatastyrelsen.epportal.lms.LmsUpdater
import dk.sundhedsdatastyrelsen.epportal.logger
import dk.sundhedsdatastyrelsen.epportal.prescriptions.PrescriptionDocumentClient
import io.javalin.http.Context
import io.javalin.http.NotFoundResponse
import io.javalin.router.JavalinDefaultRoutingApi
import java.nio.file.Path
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.time.Clock
import kotlin.time.Duration.Companion.hours
import kotlin.time.Instant
import kotlin.time.toJavaInstant

/**
 * Dispensing on a prescription: the panel next to the prescription on the prescription page. The pharmacist picks
 * the package that is dispensed from LMS, reviews, and registers the dispensation. A package that isn't in LMS can be
 * typed instead, see [Chosen].
 *
 * The panel is a series of HTML fragments that htmx swaps into the `#dispensation` element of the prescription page:
 * the form ([Handlers.panel]), the review ([Handlers.review]) and the result ([Handlers.submit]). They are served on
 * the prescription page's path, see [Fragments].
 *
 * See docs/dispensation-design.md.
 */
object Dispensations {
    data class Config(
        /** The packages that can be dispensed, from LMS. */
        val lms: LmsUpdater.Config = LmsUpdater.Config(),
        /** Where the dispensations are stored. */
        val database: String = "data/portal.sqlite",
        val pharmacy: Pharmacy = Pharmacy(),
        val cda: DispensationCda.Config = DispensationCda.Config(),
    )

    class Services(
        val lms: LmsDatabase,
        val repository: DispensationRepository,
        val client: DispensationClient,
        val cda: DispensationCda,
        val pharmacy: Pharmacy,
        /** Dispensations aren't sent anywhere, which the receipt says. */
        val simulated: Boolean,
    )

    /**
     * Loads LMS into its database and keeps it up to date, and opens the database of dispensations.
     *
     * @throws IllegalStateException if there are no LMS files, see [LmsUpdater.initialize]
     */
    fun services(config: Config): Services =
        Services(
            lms = LmsUpdater.start(config.lms),
            repository = DispensationRepository.open(Path.of(config.database)),
            // TODO: submit through OpenNCP when the portal retrieves real prescriptions
            client = DummyDispensationClient(),
            cda = DispensationCda(config.cda),
            pharmacy = config.pharmacy,
            simulated = true,
        )

    /**
     * The panel's htmx fragments, which are served on the prescription page's path, `/prescriptions/{documentId}`, by
     * [Prescriptions.registerRoutes] (see [withHtmxFragments]).
     */
    class Fragments(
        val get: List<Pair<String, (Context) -> Unit>>,
        val post: List<Pair<String, (Context) -> Unit>>,
    )

    /** Registers the routes that aren't fragments of the prescription page, and returns the [Fragments]. */
    fun registerRoutes(
        routes: JavalinDefaultRoutingApi,
        auth: AuthProvider,
        documents: PrescriptionDocumentClient,
        services: Services,
        clock: Clock,
    ): Fragments {
        val handlers = Handlers(auth, documents, services, clock)
        routes.get("/dispensations/{id}/cda", handlers::cda)
        return Fragments(
            get = listOf("dispensation" to handlers::panel, "dispensation-packages" to handlers::packages),
            post = listOf("dispensation-review" to handlers::review, "dispensation-submit" to handlers::submit),
        )
    }

    /**
     * The package that is dispensed. Chosen from LMS, or typed by the pharmacist when it isn't there, which is
     * the rare case. A typed package has only what was typed, and is never checked against LMS.
     */
    private class Chosen(
        val pkg: LmsPackage,
        val typed: Boolean,
        /** For a typed package: the varenummer of the LMS package it was typed from, if any, to go back to. */
        val typedFrom: String? = null,
    )

    /** A dispensation that has passed validation and awaits the pharmacist's go-ahead. */
    private class Draft(
        /** Also the id of the dispensation document. */
        val id: UUID,
        val owner: Principal,
        val documentId: String,
        val prescription: PrescribedItem,
        val chosen: Chosen,
        val numberOfPackages: Int,
        val createdAt: Instant,
    ) {
        /** Set by the first submit, so that a double click or a re-post doesn't send the dispensation twice. */
        val submitStarted = AtomicBoolean(false)

        @Volatile
        var result: SubmitResult? = null
    }

    private class Handlers(
        private val auth: AuthProvider,
        private val documents: PrescriptionDocumentClient,
        private val services: Services,
        private val clock: Clock,
    ) {
        private val drafts = ConcurrentHashMap<UUID, Draft>()

        private val timeFormat = DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT)
            .withLocale(Locale.of("da", "DK"))
            .withZone(ZoneId.of("Europe/Copenhagen"))

        /**
         * The form: the package search, or the chosen package (see [chosen]) with the number of packages. A typed
         * package (`typed`) is fields to fill in.
         */
        fun panel(ctx: Context) {
            val principal = auth.require(ctx)
            renderPanel(ctx, prescription(ctx, principal), chosen(ctx::queryParam), ctx.queryParam("quantity"))
        }

        /** The packages that match the search field (`q`), for the list under it. */
        fun packages(ctx: Context) {
            val principal = auth.require(ctx)
            val prescription = prescription(ctx, principal)
            val query = ctx.queryParam("q").orEmpty()
            ctx.render(
                "dispensation/packages.ftlh",
                baseModel(ctx) + packagesModel(prescription, query),
            )
        }

        /** Validates the form. Shows the form again with errors, or the review of a new draft. */
        fun review(ctx: Context) {
            val principal = auth.require(ctx)
            val prescription = prescription(ctx, principal)
            val chosen = chosen(ctx::formParam)
            val quantityText = ctx.formParam("quantity")
            val quantity = quantityText?.trim()?.toIntOrNull()?.takeIf { it in 1..MAX_PACKAGES }
            val checks = Checks(prescription, chosen, quantity)

            val errors = buildMap {
                if (chosen == null) put("package", "Vælg den pakning, der udleveres.")
                if (chosen?.typed == true) {
                    if (chosen.pkg.name.isEmpty()) put("typedName", "Angiv pakningens navn.")
                    if (chosen.pkg.packageNumber?.matches(PACKAGE_NUMBER) == false) {
                        put("typedPackageNumber", "Et varenummer er op til seks cifre.")
                    }
                }
                if (quantity == null) put("quantity", "Angiv et antal pakninger mellem 1 og $MAX_PACKAGES.")
                if (checks.confirm && ctx.formParam("confirm") == null) {
                    put("confirm", "Bekræft, at det udleverede lægemiddel svarer til det ordinerede.")
                }
            }
            if (chosen == null || quantity == null || errors.isNotEmpty()) {
                renderPanel(ctx, prescription, chosen, quantityText, errors)
                return
            }

            val now = clock.now()
            drafts.values.removeIf { it.createdAt < now - DRAFT_LIFETIME }
            val draft = Draft(
                UUID.randomUUID(), principal, ctx.pathParam("documentId"), prescription, chosen, quantity, now,
            )
            drafts[draft.id] = draft
            ctx.render(
                "dispensation/review.ftlh",
                baseModel(ctx) + mapOf(
                    "draftId" to draft.id.toString(),
                    "rx" to prescription,
                    "pkg" to chosen.pkg,
                    "packageQuery" to packageQuery(chosen),
                    "typedQuery" to typedQuery(chosen),
                    "quantity" to quantity,
                    "confirmations" to checks.confirmations,
                    "confirm" to checks.confirm,
                    "notes" to checks.notes,
                ),
            )
        }

        /** Registers the dispensation of a draft (`draft`): builds the document, stores it and submits it. */
        fun submit(ctx: Context) {
            val principal = auth.require(ctx)
            val draft = ctx.queryParam("draft")?.let { runCatching { UUID.fromString(it) }.getOrNull() }
                ?.let(drafts::get)
                ?.takeIf { it.owner == principal && it.documentId == ctx.pathParam("documentId") }
            if (draft == null) {
                // E.g. after a restart of the portal. Nothing was sent, so the pharmacist can start over.
                renderPanel(
                    ctx, prescription(ctx, principal), null, null,
                    mapOf("form" to "Udleveringen blev ikke registreret. Begynd forfra."),
                )
                return
            }

            if (draft.submitStarted.compareAndSet(false, true)) {
                val id = draft.id.toString()
                val dispensation = Dispensation(
                    id = id,
                    prescription = draft.prescription,
                    dispensed = draft.chosen.pkg,
                    numberOfPackages = draft.numberOfPackages,
                    time = clock.now().toJavaInstant(),
                    dispenserName = principal.name ?: "Ukendt",
                    pharmacy = services.pharmacy,
                )
                val cda = services.cda.build(dispensation)
                // Stored before it is sent, so there is a trace of it whatever happens next
                services.repository.insert(
                    StoredDispensation(
                        id = id,
                        prescriptionDocumentId = draft.documentId,
                        packageNumber = draft.chosen.pkg.packageNumber,
                        packageDescription = draft.chosen.pkg.description,
                        numberOfPackages = draft.numberOfPackages,
                        state = DispensationState.SUBMITTING,
                        createdBy = principal.cpr,
                        createdAt = dispensation.time,
                        cda = cda,
                    )
                )
                val result = services.client.submit(cda)
                services.repository.updateState(
                    id,
                    when (result) {
                        SubmitResult.Accepted -> DispensationState.SUBMITTED
                        is SubmitResult.Rejected -> DispensationState.REJECTED
                        is SubmitResult.Unknown -> DispensationState.UNKNOWN
                    }
                )
                log.info("Dispensation {} on prescription {}: {}", id, draft.documentId, result)
                draft.result = result
            }

            val result = draft.result
            ctx.render(
                "dispensation/result.ftlh",
                baseModel(ctx) + mapOf(
                    "id" to draft.id.toString(),
                    "pkg" to draft.chosen.pkg,
                    "packageQuery" to packageQuery(draft.chosen),
                    "quantity" to draft.numberOfPackages,
                    // No result yet: another request is sending the dispensation right now
                    "state" to when (result) {
                        null -> "SUBMITTING"
                        SubmitResult.Accepted -> "SUBMITTED"
                        is SubmitResult.Rejected -> "REJECTED"
                        is SubmitResult.Unknown -> "UNKNOWN"
                    },
                    "reason" to when (result) {
                        is SubmitResult.Rejected -> result.reason
                        is SubmitResult.Unknown -> result.reason
                        else -> null
                    },
                    "simulated" to services.simulated,
                ),
            )
        }

        /** The eDispensation document of a dispensation, for the user who dispensed. */
        fun cda(ctx: Context) {
            val principal = auth.require(ctx)
            val dispensation = services.repository.find(ctx.pathParam("id"))?.takeIf { it.createdBy == principal.cpr }
                ?: throw NotFoundResponse("Dispensation not found")
            ctx.contentType("application/xml; charset=utf-8").result(dispensation.cda)
        }

        /**
         * `base` is the path of the prescription page, which serves the panel's fragments (`?fragment=dispensation`
         * etc.), and `documentQuery` the query parameters that locate the prescription (see
         * [Prescriptions.retrieveDocument]), which every request from the panel carries on.
         */
        private fun baseModel(ctx: Context) = mapOf(
            "base" to "/prescriptions/${urlEncode(ctx.pathParam("documentId"))}",
            "documentQuery" to DOCUMENT_QUERY_PARAMS.joinToString("&") { name ->
                "$name=${urlEncode(ctx.queryParam(name).orEmpty())}"
            },
        )

        private fun urlEncode(s: String) = java.net.URLEncoder.encode(s, Charsets.UTF_8).replace("+", "%20")

        private fun prescription(ctx: Context, principal: Principal): PrescribedItem =
            PrescribedItem.parse(Prescriptions.retrieveDocument(ctx, principal, documents))

        /**
         * The chosen package from the request's parameters: one from LMS by its varenummer (`package`), or a typed
         * one (`typed`, with the fields `typed-name` etc., and `typed-from`). Null if there is none.
         */
        private fun chosen(param: (String) -> String?): Chosen? {
            if (param("typed") == null) {
                return param("package")?.let(services.lms::find)?.let { Chosen(it, typed = false) }
            }
            fun field(name: String) = param("typed-$name")?.trim()?.takeIf { it.isNotEmpty() }
            val pkg = LmsPackage(
                // Padded as in LMS. Anything else is shown again as typed, with an error.
                packageNumber = field("package-number")
                    ?.let { if (it.matches(Regex("\\d{1,6}"))) it.padStart(6, '0') else it },
                drugId = null,
                name = field("name").orEmpty(),
                formCode = null,
                formText = field("form"),
                strengthText = field("strength"),
                atcCode = field("atc")?.uppercase(),
                atcText = null,
                sizeText = field("size").orEmpty(),
                sizeValue = null,
                sizeUnitCode = null,
                sizeUnitText = null,
                packagingCode = null,
                packagingText = null,
                manufacturer = null,
            )
            return Chosen(pkg, typed = true, typedFrom = field("from")?.takeIf { services.lms.find(it) != null })
        }

        /** The query parameters that choose the package again (see [chosen]), for the links back to the form. */
        private fun packageQuery(chosen: Chosen): String {
            val pkg = chosen.pkg
            val params = if (!chosen.typed) listOf("package" to pkg.packageNumber) else listOf(
                "typed" to "true",
                "typed-name" to pkg.name,
                "typed-form" to pkg.formText,
                "typed-strength" to pkg.strengthText,
                "typed-size" to pkg.sizeText,
                "typed-atc" to pkg.atcCode,
                "typed-package-number" to pkg.packageNumber,
                "typed-from" to chosen.typedFrom,
            )
            return params
                .mapNotNull { (name, value) -> value?.takeIf { it.isNotEmpty() }?.let { "$name=${urlEncode(it)}" } }
                .joinToString("&")
        }

        /**
         * For a package from LMS: the query parameters that give the typed form, filled in with the package, for when
         * the pharmacist found something close but not quite it. Null for a typed package.
         */
        private fun typedQuery(chosen: Chosen): String? =
            if (chosen.typed) null
            else packageQuery(Chosen(chosen.pkg, typed = true, typedFrom = chosen.pkg.packageNumber))

        private fun renderPanel(
            ctx: Context,
            prescription: PrescribedItem,
            chosen: Chosen?,
            quantity: String?,
            errors: Map<String, String> = emptyMap(),
        ) {
            val checks = Checks(prescription, chosen, quantity?.trim()?.toIntOrNull())
            val model = baseModel(ctx) + mapOf(
                "rx" to prescription,
                "previous" to services.repository.findByPrescription(ctx.pathParam("documentId")).map {
                    mapOf(
                        "id" to it.id,
                        "description" to it.packageDescription,
                        "quantity" to it.numberOfPackages,
                        "time" to timeFormat.format(it.createdAt),
                        // Nothing for the normal case, a submitted dispensation
                        "state" to when (it.state) {
                            DispensationState.SUBMITTED -> null
                            DispensationState.REJECTED -> "afvist"
                            // Still submitting when the panel is shown means the answer never came
                            DispensationState.SUBMITTING, DispensationState.UNKNOWN -> "status ukendt"
                        },
                    )
                },
                "pkg" to chosen?.pkg,
                "typed" to (chosen?.typed == true),
                "typedQuery" to chosen?.let(::typedQuery),
                "typedFrom" to chosen?.typedFrom,
                "quantity" to (quantity ?: (prescription.numberOfPackages ?: 1).toString()),
                "confirmations" to checks.confirmations,
                "confirm" to checks.confirm,
                "notes" to checks.notes,
                "errors" to errors,
            )
            ctx.render(
                "dispensation/panel.ftlh",
                if (chosen == null) model + packagesModel(prescription, "") else model,
            )
        }

        private fun packagesModel(prescription: PrescribedItem, query: String): Map<String, Any?> {
            val results = services.lms.search(query, prescription.atcCode)
            return mapOf(
                "results" to results.map {
                    mapOf("p" to it, "atcDiffers" to (prescription.atcCode != null && it.atcCode != prescription.atcCode))
                },
                // With no query, the results are the packages with the prescription's ATC code
                "suggestions" to query.isBlank(),
                "moreResults" to (results.size == SEARCH_LIMIT),
            )
        }
    }

    /**
     * What the pharmacist should be aware of, given the prescription and what is dispensed. Nothing here blocks a
     * dispensation: the pharmacist decides.
     */
    private class Checks(prescription: PrescribedItem, chosen: Chosen?, quantity: Int?) {
        /** Why the dispensation has to be confirmed (see [confirm]). */
        val confirmations: List<String> = if (chosen == null) emptyList() else buildList {
            val pkg = chosen.pkg
            if (!prescription.substitutionAllowed) {
                add(
                    "Ordinationen tillader ikke substitution. Udlever kun, hvis pakningen er det danske " +
                        "modstykke til det ordinerede lægemiddel."
                )
            }
            if (prescription.atcCode == null) {
                add("Ordinationen har ingen ATC-kode.")
            } else if (pkg.atcCode != prescription.atcCode && !(chosen.typed && pkg.atcCode == null)) {
                // Not for a typed package without an ATC code: it is confirmed anyway
                add(
                    "Pakningens ATC-kode (${pkg.atcCode ?: "ingen"}) er en anden end ordinationens " +
                        "(${prescription.atcCode})."
                )
            }
        }

        /**
         * Whether the pharmacist has to confirm that what is dispensed matches the prescription before it can be
         * registered. Always for a typed package, which nothing has checked.
         */
        val confirm: Boolean = chosen?.typed == true || confirmations.isNotEmpty()

        val notes: List<String> = buildList {
            val prescribed = prescription.numberOfPackages
            if (quantity != null && prescribed != null && quantity > prescribed) {
                add("Der er ordineret $prescribed pakning(er).")
            }
        }
    }

    private val DOCUMENT_QUERY_PARAMS = listOf("patient-ref", "home-community-id", "repository-unique-id")
    private const val MAX_PACKAGES = 99
    private val PACKAGE_NUMBER = Regex("\\d{6}")
    private const val SEARCH_LIMIT = 20
    private val DRAFT_LIFETIME = 1.hours

    private val log = logger()
}
