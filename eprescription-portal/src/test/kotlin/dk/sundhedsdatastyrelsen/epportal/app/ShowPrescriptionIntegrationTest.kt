package dk.sundhedsdatastyrelsen.epportal.app

import dk.sundhedsdatastyrelsen.epportal.TestUtils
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
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import kotlin.test.assertContains
import kotlin.test.assertNotNull
import kotlin.time.Clock

class ShowPrescriptionIntegrationTest {
    private lateinit var client: OkHttpClient
    private lateinit var baseUrl: String
    private lateinit var app: Javalin

    private val documents = PrescriptionDocumentClient { params ->
        if (params.documentId == "513671704568702L3") TestUtils.resource("ep-l3-examples/${params.documentId}.xml")!!
            .readText() else null
    }

    @BeforeEach
    fun setup() {
        client =
            OkHttpClient.Builder().followRedirects(false).followSslRedirects(false).withoutConnectionReuse().build()

        val port = TestUtils.randomFreePort()
        app = WebApp.createApp(
            WebApp.Config(port),
            LocalAuth("0101019999"),
            testMasks(),
            DummyPatientSearchClient(),
            DummyPrescriptionListClient(),
            documents,
            TestUtils.cdaDisplay,
            Clock.System,
        )
        app.start(port)
        baseUrl = "http://localhost:$port"
    }

    @AfterEach
    fun tearDown() {
        app.stop()
    }

    private fun loginCookieHeader(): String {
        val resp = client.newCall(Request.Builder().url("$baseUrl/dev-login").get().build()).execute()
        return resp.headers("Set-Cookie").joinToString("; ") { it.substringBefore(';') }
    }

    /** Searches for a patient and returns the patient reference from the link to their prescriptions. */
    private fun searchForPatientRef(cookie: String): String {
        val form = FormBody.Builder().add("country", "DK").add("id.0", "010101-1234").build()
        val resp = client.newCall(
            Request.Builder().url("$baseUrl/find-patient?fragment=search").post(form).header("Cookie", cookie).build()
        ).execute()
        assertEquals(200, resp.code)
        return Regex("/prescriptions\\?patient-ref=([0-9a-f-]+)").find(resp.body.string())!!.groupValues[1]
    }

    private fun get(path: String, cookie: String? = null): Response = client.newCall(
        Request.Builder().url("$baseUrl$path").get().apply { if (cookie != null) header("Cookie", cookie) }.build()
    ).execute()

    private fun makeShowUrl(
        prescriptionId: String, patientRef: String, homeCommunityId: String = "123", repositoryUniqueId: String = "321"
    ): String =
        "/prescriptions/$prescriptionId?patient-ref=$patientRef&home-community-id=$homeCommunityId&repository-unique-id=$repositoryUniqueId"

    private fun makeDisplayUrl(
        prescriptionId: String, patientRef: String, homeCommunityId: String = "123", repositoryUniqueId: String = "321"
    ): String =
        "/prescriptions/$prescriptionId/display?patient-ref=$patientRef&home-community-id=$homeCommunityId&repository-unique-id=$repositoryUniqueId"

    @Test
    fun `the prescription page frames the sandboxed display`() {
        val prescriptionId = "513671704568702L3"
        val cookie = loginCookieHeader()
        val patientRef = searchForPatientRef(cookie)
        val resp = get(
            makeShowUrl(prescriptionId, patientRef), cookie
        )

        assertEquals(200, resp.code)
        val body = resp.body.string()
        assertContains(
            body, """src="${makeDisplayUrl(prescriptionId, patientRef)}""""
        )
        assertContains(body, """href="/prescriptions?patient-ref=$patientRef"""")
        assertContains(body, """sandbox="allow-same-origin"""")
    }

    @Test
    fun `the display renders the prescription with a restrictive CSP`() {
        val prescriptionId = "513671704568702L3"
        val cookie = loginCookieHeader()
        val patientRef = searchForPatientRef(cookie)
        val resp = get(
            makeDisplayUrl(prescriptionId, patientRef), cookie
        )

        assertEquals(200, resp.code)
        val csp = assertNotNull(resp.header("Content-Security-Policy"))
        assertContains(csp, "default-src 'none'")
        assertContains(csp, "frame-ancestors 'self'")
        assertContains(resp.body.string(), "Etindros 21")
    }

    @Test
    fun `an unknown prescription is not found`() {
        val cookie = loginCookieHeader()
        val patientRef = searchForPatientRef(cookie)
        assertEquals(404, get(makeDisplayUrl("unknown", patientRef), cookie).code)
    }

    @Test
    fun `without a patient reference the page shows an error`() {
        val resp = get("/prescriptions/513671704568702L3", loginCookieHeader())

        assertEquals(200, resp.code)
        val body = resp.body.string()
        assertContains(body, "Der er sket en fejl")
    }

    @Test
    fun `the pages require login`() {
        assertEquals(303, get("/prescriptions/513671704568702L3").code)
        assertEquals(401, get("/prescriptions/513671704568702L3/display").code)
    }
}
