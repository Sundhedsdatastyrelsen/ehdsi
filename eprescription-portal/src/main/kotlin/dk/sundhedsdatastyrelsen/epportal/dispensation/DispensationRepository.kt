package dk.sundhedsdatastyrelsen.epportal.dispensation

import org.jdbi.v3.core.Jdbi
import org.jdbi.v3.core.mapper.RowMapper
import java.nio.file.Files
import java.nio.file.Path
import java.time.Instant

enum class DispensationState {
    /** Being sent. Still in this state after the fact, the portal stopped before it got an answer. */
    SUBMITTING,
    SUBMITTED,
    REJECTED,

    /** No answer, so the prescribing country may or may not have registered it. */
    UNKNOWN,
}

/** A dispensation that the portal has sent, or tried to send, with the document it sent. */
data class StoredDispensation(
    /** The id of the eDispensation document. */
    val id: String,
    /** The document id of the prescription, as in the portal's URLs. */
    val prescriptionDocumentId: String,
    /** Null for a typed package without a varenummer. */
    val packageNumber: String?,
    val packageDescription: String,
    val numberOfPackages: Int,
    val state: DispensationState,
    /** The CPR of the user who dispensed. */
    val createdBy: String,
    val createdAt: Instant,
    val cda: String,
)

/**
 * Stores the dispensations and their eDispensation documents in SQLite. A discard of a dispensation needs the
 * document that was sent, and the documents show what the portal has sent to other countries.
 */
class DispensationRepository(private val jdbi: Jdbi) {
    init {
        jdbi.useHandle<Exception> { handle ->
            handle.execute(
                """
                CREATE TABLE IF NOT EXISTS dispensation (
                    id TEXT PRIMARY KEY,
                    prescription_document_id TEXT NOT NULL,
                    package_number TEXT,
                    package_description TEXT NOT NULL,
                    number_of_packages INTEGER NOT NULL,
                    state TEXT NOT NULL,
                    created_by TEXT NOT NULL,
                    created_at TEXT NOT NULL,
                    cda TEXT NOT NULL
                )
                """
            )
        }
    }

    fun insert(dispensation: StoredDispensation) {
        jdbi.useHandle<Exception> { handle ->
            handle.createUpdate(
                """
                INSERT INTO dispensation VALUES (
                    :id, :prescriptionDocumentId, :packageNumber, :packageDescription, :numberOfPackages, :state,
                    :createdBy, :createdAt, :cda
                )
                """
            )
                .bind("id", dispensation.id)
                .bind("prescriptionDocumentId", dispensation.prescriptionDocumentId)
                .bind("packageNumber", dispensation.packageNumber)
                .bind("packageDescription", dispensation.packageDescription)
                .bind("numberOfPackages", dispensation.numberOfPackages)
                .bind("state", dispensation.state.name)
                .bind("createdBy", dispensation.createdBy)
                .bind("createdAt", dispensation.createdAt.toString())
                .bind("cda", dispensation.cda)
                .execute()
        }
    }

    fun updateState(id: String, state: DispensationState) {
        jdbi.useHandle<Exception> { handle ->
            handle.createUpdate("UPDATE dispensation SET state = :state WHERE id = :id")
                .bind("state", state.name)
                .bind("id", id)
                .execute()
        }
    }

    fun find(id: String): StoredDispensation? =
        jdbi.withHandle<StoredDispensation?, Exception> { handle ->
            handle.createQuery("SELECT * FROM dispensation WHERE id = :id")
                .bind("id", id)
                .map(mapper)
                .findOne()
                .orElse(null)
        }

    /** The dispensations on a prescription, oldest first. */
    fun findByPrescription(prescriptionDocumentId: String): List<StoredDispensation> =
        jdbi.withHandle<List<StoredDispensation>, Exception> { handle ->
            handle.createQuery(
                "SELECT * FROM dispensation WHERE prescription_document_id = :id ORDER BY created_at"
            )
                .bind("id", prescriptionDocumentId)
                .map(mapper)
                .list()
        }

    private val mapper = RowMapper { rs, _ ->
        StoredDispensation(
            id = rs.getString("id"),
            prescriptionDocumentId = rs.getString("prescription_document_id"),
            packageNumber = rs.getString("package_number"),
            packageDescription = rs.getString("package_description"),
            numberOfPackages = rs.getInt("number_of_packages"),
            state = DispensationState.valueOf(rs.getString("state")),
            createdBy = rs.getString("created_by"),
            createdAt = Instant.parse(rs.getString("created_at")),
            cda = rs.getString("cda"),
        )
    }

    companion object {
        fun open(path: Path): DispensationRepository {
            path.toAbsolutePath().parent?.let(Files::createDirectories)
            return DispensationRepository(Jdbi.create("jdbc:sqlite:$path"))
        }
    }
}
