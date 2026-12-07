package dk.sundhedsdatastyrelsen.epportal.lms

import org.jdbi.v3.core.Jdbi
import org.jdbi.v3.core.mapper.RowMapper
import org.sqlite.SQLiteConfig
import org.sqlite.SQLiteDataSource
import java.nio.file.Files
import java.nio.file.Path

/**
 * The packages from LMS in a local SQLite database, for looking up and searching for the package that is dispensed.
 *
 * It is one denormalised table that is scanned with LIKE. LMS has about 12,000 packages, so that is fast enough, and
 * a full-text index would split strengths like "0,10+0,02 mg" in unhelpful ways.
 */
class LmsDatabase(private val jdbi: Jdbi) {
    /** Replaces the contents of the database, in one transaction. Searches meanwhile see the old contents. */
    fun replaceAll(packages: List<LmsPackage>) {
        jdbi.useTransaction<Exception> { handle ->
            handle.execute("DROP TABLE IF EXISTS package")
            handle.execute(
                """
                CREATE TABLE package (
                    package_number TEXT PRIMARY KEY,
                    drug_id TEXT NOT NULL,
                    name TEXT NOT NULL,
                    form_code TEXT,
                    form_text TEXT,
                    strength_text TEXT,
                    atc_code TEXT,
                    atc_text TEXT,
                    size_text TEXT NOT NULL,
                    size_value TEXT,
                    size_unit_code TEXT,
                    size_unit_text TEXT,
                    packaging_code TEXT,
                    packaging_text TEXT,
                    manufacturer TEXT,
                    -- For searching and sorting
                    name_norm TEXT NOT NULL,
                    size_sort REAL,
                    search_text TEXT NOT NULL
                )
                """
            )
            val batch = handle.prepareBatch(
                """
                INSERT OR REPLACE INTO package VALUES (
                    :packageNumber, :drugId, :name, :formCode, :formText, :strengthText, :atcCode, :atcText, :sizeText,
                    :sizeValue, :sizeUnitCode, :sizeUnitText, :packagingCode, :packagingText, :manufacturer, :nameNorm,
                    :sizeSort, :searchText
                )
                """
            )
            packages.forEach { p ->
                batch.bind("packageNumber", p.packageNumber)
                    .bind("drugId", p.drugId)
                    .bind("name", p.name)
                    .bind("formCode", p.formCode)
                    .bind("formText", p.formText)
                    .bind("strengthText", p.strengthText)
                    .bind("atcCode", p.atcCode)
                    .bind("atcText", p.atcText)
                    .bind("sizeText", p.sizeText)
                    .bind("sizeValue", p.sizeValue?.toPlainString())
                    .bind("sizeUnitCode", p.sizeUnitCode)
                    .bind("sizeUnitText", p.sizeUnitText)
                    .bind("packagingCode", p.packagingCode)
                    .bind("packagingText", p.packagingText)
                    .bind("manufacturer", p.manufacturer)
                    .bind("nameNorm", normalize(p.name))
                    .bind("sizeSort", p.sizeValue?.toDouble())
                    .bind("searchText", searchText(p))
                    .add()
            }
            batch.execute()
        }
    }

    fun find(packageNumber: String): LmsPackage? =
        jdbi.withHandle<LmsPackage?, Exception> { handle ->
            handle.createQuery("SELECT * FROM package WHERE package_number = :n")
                .bind("n", canonicalPackageNumber(packageNumber))
                .map(mapper)
                .findOne()
                .orElse(null)
        }

    /**
     * Searches for packages. Every word of the query must be the start of a word in the package's name, form,
     * strength, size, ATC code, package number or manufacturer.
     *
     * An exact package number comes first, then packages with [preferredAtc] (the prescribed medicine's ATC code),
     * then names that start with the query's first word.
     *
     * An empty query gives the packages with [preferredAtc]: the equivalents of what was prescribed.
     */
    fun search(query: String, preferredAtc: String?, limit: Int = 20): List<LmsPackage> {
        val tokens = normalize(query).split(' ').filter { it.isNotEmpty() }
        if (tokens.isEmpty() && preferredAtc == null) return emptyList()

        val where =
            if (tokens.isEmpty()) "atc_code = :atc"
            else tokens.indices.joinToString(" AND ") { "search_text LIKE :token$it" }
        val sql = """
            SELECT * FROM package
            WHERE $where
            ORDER BY package_number = :exact DESC, atc_code = :atc DESC, name_norm LIKE :namePrefix DESC,
                name_norm, strength_text, size_sort, package_number
            LIMIT :limit
        """
        return jdbi.withHandle<List<LmsPackage>, Exception> { handle ->
            val q = handle.createQuery(sql)
                .bind("atc", preferredAtc)
                .bind("exact", tokens.singleOrNull()?.takeIf(::isPackageNumber)?.let(::canonicalPackageNumber) ?: "")
                .bind("namePrefix", (tokens.firstOrNull() ?: "") + "%")
                .bind("limit", limit)
            // The words in search_text are each preceded by a space, so this matches the start of a word.
            tokens.forEachIndexed { i, token -> q.bind("token$i", "% $token%") }
            q.map(mapper).list()
        }
    }

    private val mapper = RowMapper { rs, _ ->
        LmsPackage(
            packageNumber = rs.getString("package_number"),
            drugId = rs.getString("drug_id"),
            name = rs.getString("name"),
            formCode = rs.getString("form_code"),
            formText = rs.getString("form_text"),
            strengthText = rs.getString("strength_text"),
            atcCode = rs.getString("atc_code"),
            atcText = rs.getString("atc_text"),
            sizeText = rs.getString("size_text"),
            sizeValue = rs.getString("size_value")?.toBigDecimal(),
            sizeUnitCode = rs.getString("size_unit_code"),
            sizeUnitText = rs.getString("size_unit_text"),
            packagingCode = rs.getString("packaging_code"),
            packagingText = rs.getString("packaging_text"),
            manufacturer = rs.getString("manufacturer"),
        )
    }

    companion object {
        fun open(path: Path): LmsDatabase {
            path.toAbsolutePath().parent?.let(Files::createDirectories)
            // WAL, so searches read the old table while replaceAll writes the new one, instead of blocking it
            val config = SQLiteConfig().apply {
                setJournalMode(SQLiteConfig.JournalMode.WAL)
                setBusyTimeout(10_000)
            }
            return LmsDatabase(Jdbi.create(SQLiteDataSource(config).apply { url = "jdbc:sqlite:$path" }))
        }

        private fun isPackageNumber(token: String) = token.length <= 6 && token.all(Char::isDigit)

        private fun canonicalPackageNumber(packageNumber: String) = packageNumber.trim().padStart(6, '0')

        /**
         * Lower case, with everything but letters, digits and the punctuation of strengths ("0,10+0,02", "1 mg/ml")
         * replaced by spaces. That also removes the LIKE wildcards.
         */
        internal fun normalize(text: String): String =
            text.lowercase()
                .map { if (it.isLetterOrDigit() || it in ",.+/") it else ' ' }
                .joinToString("")
                .trim()
                .replace(Regex(" +"), " ")

        private fun searchText(p: LmsPackage): String =
            listOfNotNull(
                p.name, p.formText, p.strengthText, p.sizeText, p.atcCode, p.manufacturer,
                // The package number as it is printed (with leading zeros) and as it is often typed (without)
                p.packageNumber, p.packageNumber?.trimStart('0'),
            ).joinToString(" ", prefix = " ") { normalize(it) }
    }
}
