package dk.sundhedsdatastyrelsen.epportal.lms

import java.math.BigDecimal
import java.nio.charset.Charset
import java.nio.file.Files
import java.nio.file.Path
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import kotlin.io.path.name

/**
 * Reads the LMS files (fixed-width records, as published on ftp.medicinpriser.dk) from a directory.
 *
 * The field positions are from "Databeskrivelse for LMS filer", see
 * https://laegemiddelstyrelsen.dk/da/tilskud/priser/medicinpriser-for-erhverv/eksempel-paa-medicinprisfiler/.
 * They are 0-based here, and 1-based in the specification.
 */
object LmsFiles {
    private val charset = Charset.forName("cp850")
    private val dateFormat = DateTimeFormatter.BASIC_ISO_DATE

    /** The files that [read] reads. */
    val FILES = listOf("lms01", "lms02", "lms09", "lms12", "lms14", "lms15", "lms22").map { "$it.txt" }

    /**
     * The number of records in a file, to compare with [LmsSystemFile.recordCounts]. That is the number of lines,
     * also those with only spaces, which [read] skips: LMS14 starts with one.
     */
    fun recordCount(directory: Path, fileName: String): Int =
        Files.readAllLines(file(directory, fileName.removeSuffix(".txt")), charset).count { it.isNotEmpty() }

    /**
     * @param today packages withdrawn, and drugs deregistered, on or before this date are left out
     * @return the packages that can be dispensed
     */
    fun read(directory: Path, today: LocalDate): List<LmsPackage> {
        data class Drug(
            val name: String,
            val formCode: String?,
            val formText: String?,
            val strengthText: String?,
            val companyId: String?,
            val atcCode: String?,
        )

        val forms = records(directory, "lms22").associate { it.field(0, 7)!! to it.field(7, 100) }
        val packagings = records(directory, "lms14").associate { it.field(0, 4)!! to it.field(14, 50) }
        // LMS15 holds several kinds of units. Type 4 is package sizes.
        val sizeUnits = records(directory, "lms15").filter { it.field(0, 1) == "4" }
            .associate { it.field(1, 3)!! to it.field(14, 50) }
        val atcTexts = records(directory, "lms12").mapNotNull { r -> r.field(0, 8)?.let { it to r.field(8, 72) } }.toMap()
        val companies = records(directory, "lms09").associate { it.field(0, 6)!! to it.field(26, 32) }

        val drugs = records(directory, "lms01")
            .filterNot { it.date(164).isOnOrBefore(today) }
            .associate { r ->
                val formCode = r.field(79, 7)
                r.field(0, 11)!! to Drug(
                    name = r.field(29, 30).orEmpty(),
                    formCode = formCode,
                    // LMS01's own form text is abbreviated
                    formText = formCode?.let(forms::get) ?: r.field(59, 20),
                    strengthText = r.field(93, 20),
                    companyId = r.field(126, 6),
                    atcCode = r.field(138, 8),
                )
            }

        return records(directory, "lms02")
            .filterNot { it.date(119).isOnOrBefore(today) }
            .mapNotNull { r ->
                val drugId = r.field(0, 11) ?: return@mapNotNull null
                val drug = drugs[drugId] ?: return@mapNotNull null
                val sizeUnitCode = r.field(67, 2)
                val packagingCode = r.field(69, 4)
                LmsPackage(
                    packageNumber = r.field(11, 6) ?: return@mapNotNull null,
                    drugId = drugId,
                    name = drug.name,
                    formCode = drug.formCode,
                    formText = drug.formText,
                    strengthText = drug.strengthText,
                    atcCode = drug.atcCode,
                    atcText = drug.atcCode?.let(atcTexts::get),
                    sizeText = r.field(29, 30).orEmpty(),
                    // Two implied decimals. Zero means that there is no numerical size.
                    sizeValue = r.field(59, 8)?.toBigIntegerOrNull()
                        ?.let { BigDecimal(it, 2).stripTrailingZeros() }
                        ?.takeIf { it.signum() > 0 },
                    sizeUnitCode = sizeUnitCode,
                    sizeUnitText = sizeUnitCode?.let(sizeUnits::get),
                    packagingCode = packagingCode,
                    packagingText = packagingCode?.let(packagings::get),
                    manufacturer = drug.companyId?.let(companies::get),
                )
            }
    }

    /** The records of e.g. `lms01.txt`. The file name's case differs between sources. */
    private fun records(directory: Path, file: String): List<String> =
        Files.readAllLines(file(directory, file), charset).filter { it.isNotBlank() }

    private fun file(directory: Path, file: String): Path =
        Files.list(directory).use { paths ->
            paths.filter { it.name.equals("$file.txt", ignoreCase = true) }.findFirst().orElse(null)
        } ?: throw IllegalArgumentException("No $file.txt in $directory")

    /** The trimmed field, or null if it is blank or the record is too short to have it. */
    private fun String.field(start: Int, size: Int): String? =
        if (start >= length) null else substring(start, minOf(length, start + size)).trim().ifEmpty { null }

    private fun String.date(start: Int): LocalDate? =
        field(start, 8)?.let { runCatching { LocalDate.parse(it, dateFormat) }.getOrNull() }

    private fun LocalDate?.isOnOrBefore(other: LocalDate): Boolean = this != null && !isAfter(other)
}
