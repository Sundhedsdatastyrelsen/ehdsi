package dk.sundhedsdatastyrelsen.epportal.lms

import java.nio.charset.Charset
import java.nio.file.Files
import java.nio.file.Path
import java.time.LocalDate
import java.time.format.DateTimeFormatter

/**
 * `system.txt`, which comes with the LMS files: the date of the data, and how many records each file has.
 *
 * The header is e.g. `0012.0 LMS-TAKST  ...  20261207  ...`, with the date at column 48 (1-based). Each file is a
 * record like `10Grunddata pakning             LMS02.txt   0113350`: the file name at column 33, and the number of
 * records in the last five of the seven digits at column 45.
 */
data class LmsSystemFile(
    val date: LocalDate,
    /** By lower case file name, e.g. `lms02.txt`. */
    val recordCounts: Map<String, Int>,
) {
    companion object {
        const val FILE_NAME = "system.txt"

        fun read(directory: Path): LmsSystemFile =
            parse(Files.readAllLines(directory.resolve(FILE_NAME), Charset.forName("cp850")))

        fun parse(lines: List<String>): LmsSystemFile {
            val header = lines.firstOrNull() ?: throw IllegalArgumentException("$FILE_NAME is empty")
            val date = runCatching { LocalDate.parse(header.substring(47, 55), DateTimeFormatter.BASIC_ISO_DATE) }
                .getOrElse { throw IllegalArgumentException("No date in the header of $FILE_NAME: '$header'", it) }
            val recordCounts = lines.filter { it.startsWith("10") && it.length >= 51 }.associate {
                it.substring(32, 44).trim().lowercase() to it.substring(46, 51).toInt()
            }
            return LmsSystemFile(date, recordCounts)
        }
    }
}
