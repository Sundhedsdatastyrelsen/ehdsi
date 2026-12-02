package dk.sundhedsdatastyrelsen.epportal.app

import assertk.assertThat
import assertk.assertions.isNotNull
import assertk.assertions.isTrue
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
import kotlin.test.assertFalse
import kotlin.time.Clock

class FindPatientIntegrationTest {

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

    @Test
    fun `unauthenticated find-patient redirects to home with an error`() {
        val resp = client.newCall(Request.Builder().url("$baseUrl/find-patient").get().build()).execute()
        assertEquals(303, resp.code)
        assertEquals("/?error=not-authorized", resp.headers["Location"])
    }

    @Test
    fun `unauthenticated htmx request is told to redirect to home with an error`() {
        val form = FormBody.Builder().add("country", "DK").add("id.0", "010101-1234").build()
        val req = Request.Builder()
            .url("$baseUrl/find-patient?fragment=search")
            .post(form)
            .header("HX-Request", "true")
            .build()
        val resp = client.newCall(req).execute()
        assertEquals(401, resp.code)
        assertEquals("/?error=not-authorized", resp.headers["HX-Redirect"])
    }

    @Test
    fun `unauthenticated non-htmx request is a plain 401`() {
        val form = FormBody.Builder().add("country", "DK").add("id.0", "010101-1234").build()
        val req = Request.Builder().url("$baseUrl/find-patient?fragment=search").post(form).build()
        val resp = client.newCall(req).execute()
        assertEquals(401, resp.code)
        assertEquals(null, resp.headers["HX-Redirect"])
    }

    @Test
    fun `session cookie is SameSite Lax`() {
        val resp = client.newCall(Request.Builder().url("$baseUrl/dev-login").get().build()).execute()
        assertContains(resp.headers("Set-Cookie").joinToString(), "SameSite=Lax")
    }

    private fun searchWithHeaders(vararg headers: Pair<String, String>): Int {
        val form = FormBody.Builder().add("country", "DK").add("id.0", "010101-1234").build()
        val req = Request.Builder()
            .url("$baseUrl/find-patient?fragment=search")
            .post(form)
            .header("Cookie", loginCookieHeader())
            .apply { headers.forEach { (k, v) -> header(k, v) } }
            .build()
        return client.newCall(req).execute().code
    }

    @Test
    fun `cross-site post is rejected`() {
        assertEquals(403, searchWithHeaders("Sec-Fetch-Site" to "cross-site"))
        assertEquals(403, searchWithHeaders("Sec-Fetch-Site" to "same-site"))
    }

    @Test
    fun `same-origin post is accepted`() {
        assertEquals(200, searchWithHeaders("Sec-Fetch-Site" to "same-origin", "Origin" to baseUrl))
    }

    @Test
    fun `post from a foreign origin is rejected when Sec-Fetch-Site is missing`() {
        assertEquals(403, searchWithHeaders("Origin" to "https://evil.example"))
        assertEquals(403, searchWithHeaders("Origin" to "null"))
    }

    @Test
    fun `post from our own origin is accepted when Sec-Fetch-Site is missing`() {
        assertEquals(200, searchWithHeaders("Origin" to baseUrl))
    }

    @Test
    fun `find-patient page lists the configured countries`() {
        val cookieHeader = loginCookieHeader()
        val req = Request.Builder().url("$baseUrl/find-patient").get().header("Cookie", cookieHeader).build()
        val resp = client.newCall(req).execute()
        assertEquals(200, resp.code)
        val body = resp.body.string()
        assertContains(body, "Danmark")
        assertContains(body, "Finland")
    }

    @Test
    fun `find-patient fields fragment for DK contains its field`() {
        val cookieHeader = loginCookieHeader()
        val req = Request.Builder()
            .url("$baseUrl/find-patient?fragment=fields&country=DK")
            .get()
            .header("Cookie", cookieHeader)
            .build()
        val resp = client.newCall(req).execute()
        assertEquals(200, resp.code)
        val body = resp.body.string()
        assertContains(body, "Nationalt ID-kortnummer")
        assertContains(body, "name=\"id.0\"")
        assertContains(body, "<div id=\"search-results\" hx-swap-oob=\"innerHTML\"></div>")
    }

    @Test
    fun `find-patient fields fragment without a country has no fields but clears the results`() {
        val cookieHeader = loginCookieHeader()
        val req = Request.Builder()
            .url("$baseUrl/find-patient?fragment=fields&country=")
            .get()
            .header("Cookie", cookieHeader)
            .build()
        val resp = client.newCall(req).execute()
        assertEquals(200, resp.code)
        val body = resp.body.string()
        assertFalse(body.contains("name=\"id.0\""))
        assertContains(body, "<div id=\"search-results\" hx-swap-oob=\"innerHTML\"></div>")
    }

    @Test
    fun `find-patient fields fragment for unknown country is a 400`() {
        val cookieHeader = loginCookieHeader()
        val req = Request.Builder()
            .url("$baseUrl/find-patient?fragment=fields&country=SE")
            .get()
            .header("Cookie", cookieHeader)
            .build()
        val resp = client.newCall(req).execute()
        assertEquals(400, resp.code)
    }

    @Test
    fun `searching DK with a valid id returns the patient and the fields`() {
        val cookieHeader = loginCookieHeader()
        val form = FormBody.Builder().add("country", "DK").add("id.0", "010101-1234").build()
        val req = Request.Builder()
            .url("$baseUrl/find-patient?fragment=search")
            .post(form)
            .header("Cookie", cookieHeader)
            .build()
        val resp = client.newCall(req).execute()
        assertEquals(200, resp.code)
        assertEquals("no-store", resp.headers["Cache-Control"])
        val body = resp.body.string()
        assertContains(body, "Testersen")
        assertContains(body, "010101-1234 (1.2.208.176.1.2)")
        assertContains(body, "hx-swap-oob=\"innerMorph\"")
        val patientRef = Regex("href=\"/prescriptions\\?patient-ref=([^\"]+)\"").find(body)?.groupValues?.get(1)
        assertThat(patientRef).isNotNull()
        assertThat(runCatching { UUID.fromString(patientRef) }.isSuccess).isTrue()
        assertFalse(body.contains("text-red"))
    }

    private fun validate(cookieHeader: String, vararg params: Pair<String, String>): Response {
        val form = FormBody.Builder().apply { params.forEach { (k, v) -> add(k, v) } }.build()
        val req = Request.Builder()
            .url("$baseUrl/find-patient?fragment=validate")
            .post(form)
            .header("Cookie", cookieHeader)
            .build()
        return client.newCall(req).execute()
    }

    private fun validateOk(cookieHeader: String, vararg params: Pair<String, String>): String {
        val resp = validate(cookieHeader, *params)
        assertEquals(200, resp.code)
        assertEquals("no-store", resp.headers["Cache-Control"])
        return resp.body.string()
    }

    @Test
    fun `validating a field with an invalid value returns its format error`() {
        val body = validateOk(loginCookieHeader(), "country" to "DK", "field" to "0", "id.0" to "abc")
        assertContains(body, "Ugyldigt format")
        assertFalse(body.contains("form-error"))
    }

    @Test
    fun `validating a valid field returns no error and clears the form-level error`() {
        val body = validateOk(loginCookieHeader(), "country" to "DK", "field" to "0", "id.0" to "010101-1234")
        assertFalse(body.contains("text-red"))
        assertContains(body, "<div id=\"form-error\" hx-swap-oob=\"innerHTML\"></div>")
    }

    @Test
    fun `validating a blank optional field returns no errors`() {
        val body = validateOk(loginCookieHeader(), "country" to "FI", "field" to "0", "id.0" to "")
        assertFalse(body.contains("text-red"))
        assertFalse(body.contains("form-error"))
    }

    @Test
    fun `validating a blank mandatory field returns its required error`() {
        val body = validateOk(loginCookieHeader(), "country" to "DK", "field" to "0", "id.0" to "")
        assertContains(body, "Feltet skal udfyldes")
    }

    @Test
    fun `validating an unknown field index is a 400`() {
        // DK has a single field
        val resp = validate(loginCookieHeader(), "country" to "DK", "field" to "1", "id.0" to "abc")
        assertEquals(400, resp.code)
    }

    @Test
    fun `searching DK with an invalid id shows a format error`() {
        val cookieHeader = loginCookieHeader()
        val form = FormBody.Builder().add("country", "DK").add("id.0", "abc").build()
        val req = Request.Builder()
            .url("$baseUrl/find-patient?fragment=search")
            .post(form)
            .header("Cookie", cookieHeader)
            .build()
        val resp = client.newCall(req).execute()
        assertEquals(422, resp.code)
        assertEquals("no-store", resp.headers["Cache-Control"])
        val body = resp.body.string()
        assertContains(body, "Ugyldigt format")
        assertFalse(body.contains("Testersen"))
    }

    @Test
    fun `searching FI with a blank id shows the form-level error`() {
        val cookieHeader = loginCookieHeader()
        val form = FormBody.Builder().add("country", "FI").add("id.0", "").build()
        val req = Request.Builder()
            .url("$baseUrl/find-patient?fragment=search")
            .post(form)
            .header("Cookie", cookieHeader)
            .build()
        val resp = client.newCall(req).execute()
        assertEquals(422, resp.code)
        assertContains(resp.body.string(), "Udfyld mindst ét felt")
    }

    @Test
    fun `an invalid input is escaped when the form is re-rendered`() {
        val cookieHeader = loginCookieHeader()
        val form = FormBody.Builder().add("country", "DK").add("id.0", "<script>").build()
        val req = Request.Builder()
            .url("$baseUrl/find-patient?fragment=search")
            .post(form)
            .header("Cookie", cookieHeader)
            .build()
        val resp = client.newCall(req).execute()
        val body = resp.body.string()
        assertContains(body, "&lt;script&gt;")
        assertFalse(body.contains("<script>"))
    }
}
