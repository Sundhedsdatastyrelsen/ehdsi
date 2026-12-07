package dk.sundhedsdatastyrelsen.epportal.app

import dk.sundhedsdatastyrelsen.epportal.TestUtils
import dk.sundhedsdatastyrelsen.epportal.dispensation.DispensationCda
import dk.sundhedsdatastyrelsen.epportal.dispensation.DispensationClient
import dk.sundhedsdatastyrelsen.epportal.dispensation.DispensationRepository
import dk.sundhedsdatastyrelsen.epportal.dispensation.DispensationState
import dk.sundhedsdatastyrelsen.epportal.dispensation.Pharmacy
import dk.sundhedsdatastyrelsen.epportal.dispensation.SubmitResult
import dk.sundhedsdatastyrelsen.epportal.lms.LmsDatabase
import dk.sundhedsdatastyrelsen.epportal.lms.LmsFiles
import dk.sundhedsdatastyrelsen.epportal.patient.DummyPatientSearchClient
import dk.sundhedsdatastyrelsen.epportal.prescriptions.DummyPrescriptionListClient
import dk.sundhedsdatastyrelsen.epportal.prescriptions.PrescriptionDocumentClient
import dk.sundhedsdatastyrelsen.epportal.testMasks
import dk.sundhedsdatastyrelsen.epportal.withoutConnectionReuse
import io.javalin.Javalin
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.time.LocalDate
import kotlin.test.assertContains
import kotlin.time.Clock

/** The prescription is Etindros 21 (ATC G03AA12, one package). The LMS fixture is in `src/test/resources/lms`. */
class DispensationsIntegrationTest {
    private val client = OkHttpClient.Builder().followRedirects(false).withoutConnectionReuse().build()
    private lateinit var baseUrl: String
    private lateinit var app: Javalin
    private lateinit var repository: DispensationRepository

    /** What the fake prescribing country answers, and what it was sent. */
    private var answer: SubmitResult = SubmitResult.Accepted
    private val submitted = mutableListOf<String>()

    private val documentId = "513671704568702L3"
    private val documents = PrescriptionDocumentClient { params ->
        if (params.documentId == documentId) TestUtils.resource("ep-l3-examples/$documentId.xml")!!.readText() else null
    }
    private val page = "/prescriptions/$documentId"

    /** Where the prescription is, as the panel's requests carry it. Set up by a patient search. */
    private lateinit var documentQuery: String

    /** The panel's [fragment] of the prescription page, with [documentQuery]. */
    private fun panel(fragment: String = "dispensation") = "$page?fragment=$fragment&$documentQuery"

    /** As [panel], escaped as in the HTML. */
    private fun panelHtml(fragment: String = "dispensation") = panel(fragment).replace("&", "&amp;")

    @BeforeEach
    fun setup(@TempDir tempDir: Path) {
        val lms = LmsDatabase.open(tempDir.resolve("lms.sqlite"))
        lms.replaceAll(LmsFiles.read(Path.of("src/test/resources/lms"), LocalDate.of(2025, 4, 3)))
        repository = DispensationRepository.open(tempDir.resolve("portal.sqlite"))
        val services = Dispensations.Services(
            lms = lms,
            repository = repository,
            client = DispensationClient { cda -> submitted.add(cda); answer },
            cda = DispensationCda(),
            pharmacy = Pharmacy(),
            simulated = false,
        )

        val port = TestUtils.randomFreePort()
        app = WebApp.createApp(
            WebApp.Config(port), LocalAuth("0101019999"), testMasks(), DummyPatientSearchClient(),
            DummyPrescriptionListClient(), documents, TestUtils.cdaDisplay, Clock.System, services,
        )
        app.start(port)
        baseUrl = "http://localhost:$port"

        val search = post("/find-patient?fragment=search", "country" to "DK", "id.0" to "010101-1234").body.string()
        val patientRef = Regex("/prescriptions\\?patient-ref=([0-9a-f-]+)").find(search)!!.groupValues[1]
        documentQuery = "patient-ref=$patientRef&home-community-id=123&repository-unique-id=321"
    }

    @AfterEach
    fun tearDown() {
        app.stop()
    }

    private fun request(path: String, cpr: String? = "0101019999") =
        Request.Builder().url("$baseUrl$path").apply { if (cpr != null) header("X-Dev-CPR", cpr) }

    private fun get(path: String, cpr: String? = "0101019999"): Response =
        client.newCall(request(path, cpr).get().build()).execute()

    private fun post(path: String, vararg form: Pair<String, String>): Response {
        val body = FormBody.Builder().apply { form.forEach { (name, value) -> add(name, value) } }.build()
        return client.newCall(request(path).post(body).build()).execute()
    }

    /** Posts the panel's form. */
    private fun review(vararg form: Pair<String, String>): Response = post(panel("dispensation-review"), *form)

    /** Posts a valid form, and returns the path that registers the draft. */
    private fun draft(packageNumber: String = "139692", quantity: String = "1"): String {
        val review = review("package" to packageNumber, "quantity" to quantity).body.string()
        assertContains(review, "Kontrollér udleveringen")
        return Regex("""hx-post="([^"]+)"""").find(review)!!.groupValues[1].replace("&amp;", "&")
    }

    @Test
    fun `the prescription page loads the panel`() {
        val body = get("$page?$documentQuery").body.string()

        assertContains(body, """hx-get="${panel()}"""")
    }

    @Test
    fun `the panel shows the prescription and suggests packages with its ATC code`() {
        val body = get(panel()).body.string()

        assertContains(body, "Etindros 21")
        assertContains(body, "Pakninger med samme ATC-kode")
        assertContains(body, """hx-get="${panelHtml()}&amp;package=092937"""")
        assertContains(body, """hx-get="${panelHtml()}&amp;package=139692"""")
        assertFalse(body.contains("Loette"))
    }

    @Test
    fun `the search finds packages and marks those with another ATC code`() {
        val body = get("${panel("dispensation-packages")}&q=loette").body.string()

        assertContains(body, """hx-get="${panelHtml()}&amp;package=525618"""")
        assertContains(body, "anden ATC-kode")
        assertContains(get("${panel("dispensation-packages")}&q=nothing").body.string(), "Ingen pakninger fundet")
    }

    @Test
    fun `a chosen package gives the form, with a confirmation when the ATC code differs`() {
        val same = get("${panel()}&package=139692").body.string()
        assertContains(same, "Etindros 28")
        assertContains(same, """name="quantity"""")
        // Tilbage goes back to the search
        assertContains(same, """hx-get="${panelHtml()}"""")
        assertFalse(same.contains("""name="confirm""""))

        assertContains(get("${panel()}&package=525618").body.string(), """name="confirm"""")
    }

    @Test
    fun `an invalid form is shown again with errors`() {
        assertContains(review("quantity" to "1").body.string(), "Vælg den pakning")
        assertContains(review("package" to "139692", "quantity" to "0").body.string(), "Angiv et antal")
        assertContains(review("package" to "525618", "quantity" to "1").body.string(), "Bekræft, at")
        assertEquals(emptyList<String>(), submitted)
    }

    @Test
    fun `a confirmed package with another ATC code can be dispensed`() {
        val review = review("package" to "525618", "quantity" to "1", "confirm" to "on").body.string()

        assertContains(review, "Kontrollér udleveringen")
        assertContains(review, "Du har bekræftet")
    }

    @Test
    fun `registering a draft stores and submits the document once`() {
        val submit = draft(quantity = "2")
        assertEquals(emptyList<String>(), submitted)

        val result = post(submit).body.string()
        assertContains(result, "Udleveringen er registreret")
        // A double click or a re-post shows the same result without submitting again
        assertContains(post(submit).body.string(), "Udleveringen er registreret")

        assertEquals(1, submitted.size)
        val stored = repository.findByPrescription(documentId).single()
        assertEquals(DispensationState.SUBMITTED, stored.state)
        assertEquals("139692", stored.packageNumber)
        assertEquals(2, stored.numberOfPackages)
        assertEquals(submitted.single(), stored.cda)

        // The document can be fetched by the user who dispensed, and the panel lists the dispensation
        val cda = get("/dispensations/${stored.id}/cda")
        assertEquals(200, cda.code)
        assertEquals(stored.cda, cda.body.string())
        assertEquals(404, get("/dispensations/${stored.id}/cda", cpr = "1111111118").code)
        assertContains(get(panel()).body.string(), "Udleveringer registreret i portalen")
    }

    @Test
    fun `a package that isn't in LMS can be typed, and is always confirmed`() {
        assertContains(get(panel()).body.string(), """hx-get="${panelHtml()}&amp;typed=true"""")
        val form = get("${panel()}&typed=true").body.string()
        assertContains(form, """name="typed-name"""")
        assertContains(form, """name="confirm"""")

        val typed = arrayOf(
            "typed" to "true", "typed-name" to "Etindros <21>", "typed-form" to "tabletter", "typed-size" to " ",
            "typed-package-number" to "1234", "quantity" to "1",
        )
        assertContains(review(*typed).body.string(), "Bekræft, at")
        val invalid = review("typed" to "true", "typed-package-number" to "1234567", "quantity" to "1").body.string()
        assertContains(invalid, "Angiv pakningens navn")
        assertContains(invalid, "Et varenummer er op til seks cifre")
        // What was typed is shown again
        assertContains(invalid, """value="1234567"""")

        val review = review(*typed, "confirm" to "on").body.string()
        assertContains(review, "Du har bekræftet")
        assertContains(review, "Etindros &lt;21&gt;")
        // Tilbage goes back to the form with what was typed
        assertContains(
            review,
            "typed=true&amp;typed-name=Etindros%20%3C21%3E&amp;typed-form=tabletter&amp;typed-package-number=001234" +
                "&amp;quantity=1",
        )

        val submit = Regex("""hx-post="([^"]+)"""").find(review)!!.groupValues[1].replace("&amp;", "&")
        assertContains(post(submit).body.string(), "Udleveringen er registreret")
        val stored = repository.findByPrescription(documentId).single()
        assertEquals("001234", stored.packageNumber)
        assertEquals("Etindros <21>, tabletter", stored.packageDescription)
        assertContains(stored.cda, "<name>Etindros &lt;21&gt;</name>")
        assertContains(stored.cda, """<code nullFlavor="UNK"/>""")
    }

    @Test
    fun `a package from LMS can be typed instead, filled in with the package`() {
        val typedEtindros = "typed=true&amp;typed-name=Etindros%2028&amp;typed-form=filmovertrukne%20tabletter" +
            "&amp;typed-strength=3%2B0%2C02%20mg"
        assertContains(get("${panel()}&package=139692").body.string(), "${panelHtml()}&amp;$typedEtindros")

        val review = review("package" to "139692", "quantity" to "2").body.string()
        assertContains(review, "${panelHtml()}&amp;$typedEtindros")
        assertContains(review, "typed-package-number=139692&amp;typed-from=139692&amp;quantity=2")

        // The typed form goes back to the LMS package it was typed from, also after a review
        val back = """hx-get="${panelHtml()}&amp;package=139692""""
        assertContains(get("${panel()}&typed=true&typed-name=Etindros&typed-from=139692").body.string(), back)
        val fromReview = review(
            "typed" to "true", "typed-name" to "Etindros", "typed-from" to "139692",
            "quantity" to "1", "confirm" to "on",
        ).body.string()
        assertContains(fromReview, "typed-from=139692&amp;quantity=1")
        assertFalse(get("${panel()}&typed=true&typed-from=999999").body.string().contains("package=999999"))

        val typedReview = review("typed" to "true", "typed-name" to "Etindros 28", "quantity" to "1", "confirm" to "on")
        assertFalse(typedReview.body.string().contains("Ret pakningen manuelt"))
    }

    @Test
    fun `a rejected dispensation is stored as rejected, and the pharmacist can go back`() {
        answer = SubmitResult.Rejected("The prescription is already dispensed")

        val result = post(draft()).body.string()

        assertContains(result, "Udleveringen blev afvist")
        assertContains(result, "The prescription is already dispensed")
        assertContains(result, """hx-get="${panelHtml()}&amp;package=139692&amp;quantity=1"""")
        assertEquals(DispensationState.REJECTED, repository.findByPrescription(documentId).single().state)
        assertContains(get(panel()).body.string(), "(afvist)")
    }

    @Test
    fun `a dispensation without an answer is stored as unknown, and is not offered again`() {
        answer = SubmitResult.Unknown("Timeout")

        val result = post(draft()).body.string()

        assertContains(result, "status er ukendt")
        assertFalse(result.contains("hx-post"))
        assertEquals(DispensationState.UNKNOWN, repository.findByPrescription(documentId).single().state)
    }

    @Test
    fun `a draft belongs to the user and the prescription it was made for`() {
        val submit = draft()

        val other = client.newCall(request(submit, cpr = "1111111118").post(FormBody.Builder().build()).build())
        // The patient ref is the other user's, so the prescription isn't found for them
        assertEquals(404, other.execute().code)
        val unknownDraft = "${panel("dispensation-submit")}&draft=00000000-0000-0000-0000-000000000000"
        assertContains(post(unknownDraft).body.string(), "blev ikke registreret")
        assertEquals(emptyList<String>(), submitted)
    }

    @Test
    fun `the panel requires login, and an unknown prescription is not found`() {
        assertEquals(401, get(panel(), cpr = null).code)
        assertEquals(404, get("/prescriptions/unknown?fragment=dispensation&$documentQuery").code)
        // Without the patient ref etc., the prescription can't be retrieved
        assertEquals(404, get("$page?fragment=dispensation").code)
    }
}
