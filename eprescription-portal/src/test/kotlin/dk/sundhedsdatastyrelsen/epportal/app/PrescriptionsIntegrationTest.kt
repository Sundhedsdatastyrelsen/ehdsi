package dk.sundhedsdatastyrelsen.epportal.app

import dk.sundhedsdatastyrelsen.epportal.TestUtils
import dk.sundhedsdatastyrelsen.epportal.patient.DummyPatientSearchClient
import dk.sundhedsdatastyrelsen.epportal.prescriptions.DummyPrescriptionListClient
import dk.sundhedsdatastyrelsen.epportal.prescriptions.DummyPrescriptionDocumentClient
import dk.sundhedsdatastyrelsen.epportal.testMasks
import dk.sundhedsdatastyrelsen.epportal.withoutConnectionReuse
import io.javalin.Javalin
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.util.UUID
import kotlin.test.assertContains
import kotlin.time.Clock

class PrescriptionsIntegrationTest {

    private lateinit var client: OkHttpClient
    private var baseUrl: String = ""
    private lateinit var app: Javalin

    @BeforeEach
    fun setup() {
        client = OkHttpClient.Builder()
            .followRedirects(false)
            .followSslRedirects(false)
            .withoutConnectionReuse()
            .build()

        val port = TestUtils.randomFreePort()
        app = WebApp.createApp(
            WebApp.Config(port),
            LocalAuth("0101019999"),
            testMasks(),
            DummyPatientSearchClient(), DummyPrescriptionListClient(),
            DummyPrescriptionDocumentClient(),
            TestUtils.cdaDisplay,
            Clock.System
        )
        app.start(port)
        baseUrl = "http://localhost:$port"
    }

    @AfterEach
    fun tearDown() {
        app.stop()
    }

    private fun loginCookieHeader(cpr: String = "0101019999"): String {
        val resp = client.newCall(Request.Builder().url("$baseUrl/dev-login?cpr=$cpr").get().build()).execute()
        val cookies = resp.headers("Set-Cookie")
        return cookies.joinToString("; ") { it.substringBefore(';') }
    }

    /** Searches for a patient and returns the patient reference from the link to their prescriptions. */
    private fun searchForPatientRef(cookieHeader: String): String {
        val form = FormBody.Builder().add("country", "DK").add("id.0", "010101-1234").build()
        val req = Request.Builder()
            .url("$baseUrl/find-patient?fragment=search")
            .post(form)
            .header("Cookie", cookieHeader)
            .build()
        val resp = client.newCall(req).execute()
        assertEquals(200, resp.code)
        val body = resp.body.string()
        return Regex("/prescriptions\\?patient-ref=([0-9a-f-]+)").find(body)!!.groupValues[1]
    }

    @Test
    fun `prescriptions page redirects to home with an error message if not logged in`() {
        val resp = client.newCall(Request.Builder().url("$baseUrl/prescriptions").get().build()).execute()
        assertEquals(303, resp.code)
        assertEquals("/?error=not-authorized", resp.headers["Location"])
    }

    private fun getPrescriptions(cookieHeader: String, query: String): Response {
        val req = Request.Builder()
            .url("$baseUrl/prescriptions$query")
            .get()
            .header("Cookie", cookieHeader)
            .build()
        return client.newCall(req).execute()
    }

    @Test
    fun `prescriptions page loads the prescription list when logged in`() {
        val cookieHeader = loginCookieHeader()
        val patientRef = searchForPatientRef(cookieHeader)

        val resp = getPrescriptions(cookieHeader, "?patient-ref=$patientRef")
        assertEquals(200, resp.code)
        assertContains(resp.body.string(), "/prescriptions?fragment=list&patient-ref=$patientRef")
    }

    @Test
    fun `prescription list renders the example prescriptions when logged in`() {
        val cookieHeader = loginCookieHeader()
        val patientRef = searchForPatientRef(cookieHeader)

        val resp = getPrescriptions(cookieHeader, "?fragment=list&patient-ref=$patientRef")
        assertEquals(200, resp.code)
        val body = resp.body.string()
        assertContains(body, "Diazepam")
        assertContains(body, "N02BE01")
        assertContains(body, "Ja, generisk")
    }

    @Test
    fun `prescriptions page with an unknown fragment is a bad request`() {
        val resp = getPrescriptions(loginCookieHeader(), "?fragment=nope")
        assertEquals(400, resp.code)
    }

    @Test
    fun `prescriptions page without a patient reference shows the error`() {
        val resp = getPrescriptions(loginCookieHeader(), "")
        assertEquals(200, resp.code)
        val body = resp.body.string()
        assertContains(body, "Der er sket en fejl")
    }

    @Test
    fun `prescriptions page with a malformed patient reference shows the error`() {
        val resp = getPrescriptions(loginCookieHeader(), "?patient-ref=not-a-uuid")
        assertEquals(200, resp.code)
        val body = resp.body.string()
        assertContains(body, "Der er sket en fejl")
    }

    @Test
    fun `prescriptions page with another user's patient reference shows the error`() {
        val patientRef = searchForPatientRef(loginCookieHeader("1212121234"))
        val resp = getPrescriptions(loginCookieHeader("0101010001"), "?patient-ref=$patientRef")
        assertEquals(200, resp.code)
        val body = resp.body.string()
        assertContains(body, "Der er sket en fejl")
    }

    @Test
    fun `prescriptions page with an unknown patient reference shows the error`() {
        val resp = getPrescriptions(loginCookieHeader(), "?patient-ref=${UUID.randomUUID()}")
        assertEquals(200, resp.code)
        val body = resp.body.string()
        assertContains(body, "Der er sket en fejl")
    }
}
