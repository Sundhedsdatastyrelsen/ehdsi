package dk.sundhedsdatastyrelsen.epportal.lms

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.math.BigDecimal
import java.nio.file.Path
import java.time.LocalDate

/** The fixture in `src/test/resources/lms` is a few drugs from the real LMS files, with the complete code tables. */
class LmsTest {
    private val directory = Path.of("src/test/resources/lms")
    private val today = LocalDate.of(2025, 4, 3)

    private lateinit var database: LmsDatabase

    @BeforeEach
    fun setup(@TempDir tempDir: Path) {
        database = LmsDatabase.open(tempDir.resolve("lms.sqlite"))
        database.replaceAll(LmsFiles.read(directory, today))
    }

    private fun search(query: String, atc: String? = null) = database.search(query, atc).map { it.packageNumber }

    @Test
    fun `a package is read with its drug and the texts of its codes`() {
        assertEquals(
            LmsPackage(
                packageNumber = "092937",
                drugId = "28105050912",
                name = "Etindros 21",
                formCode = "TABFILM",
                formText = "filmovertrukne tabletter",
                strengthText = "3+0,02 mg",
                atcCode = "G03AA12",
                atcText = "Drospirenon og ethinylestradiol",
                sizeText = "63 stk. (3 x 21) (blister)",
                sizeValue = BigDecimal("63"),
                sizeUnitCode = "ST",
                sizeUnitText = "stk.",
                packagingCode = "BLI",
                packagingText = "Blister",
                manufacturer = "Exeltis",
            ),
            database.find("092937"),
        )
    }

    @Test
    fun `a withdrawn package is left out from the date it is withdrawn`() {
        // Package 000189 was withdrawn on 2025-03-03
        assertNull(database.find("000189"))
        val before = LmsFiles.read(directory, LocalDate.of(2025, 3, 2))
        assertEquals(1, before.count { it.packageNumber == "000189" })
    }

    @Test
    fun `a package number is found with and without leading zeros`() {
        assertEquals("Etindros 21", database.find("92937")?.name)
        assertEquals(listOf("092937"), search("92937"))
        assertEquals(listOf("092937"), search("092937"))
    }

    @Test
    fun `every word must match the start of a word, in any order and case`() {
        assertEquals(listOf("092937", "139692"), search("etin"))
        assertEquals(listOf("139692"), search("28 ETINDROS"))
        assertEquals(listOf("525618"), search("loette 0,10"))
        assertEquals(listOf("092937", "139692", "525618"), search("filmov"))
        assertEquals(listOf("092937", "139692"), search("g03aa12"))
        assertEquals(emptyList<String>(), search("tindros"))
        assertEquals(emptyList<String>(), search("etindros kemadrin"))
    }

    @Test
    fun `wildcards in the query are not wildcards`() {
        assertEquals(emptyList<String>(), search("%"))
        assertEquals(emptyList<String>(), search("_tindros"))
    }

    @Test
    fun `packages with the preferred ATC code come first`() {
        assertEquals(listOf("092937", "139692", "525618"), search("filmov", atc = "G03AA12"))
        assertEquals(listOf("525618", "092937", "139692"), search("filmov", atc = "G03AA07"))
    }

    @Test
    fun `an empty query gives the packages with the preferred ATC code`() {
        assertEquals(listOf("092937", "139692"), search("", atc = "G03AA12"))
        assertEquals(emptyList<String>(), search("  ", atc = null))
    }
}
