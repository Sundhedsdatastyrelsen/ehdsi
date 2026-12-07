package dk.sundhedsdatastyrelsen.epportal.dispensation

import dk.sundhedsdatastyrelsen.epportal.logger

sealed interface SubmitResult {
    data object Accepted : SubmitResult

    /** The prescribing country, or an NCP on the way, refused the dispensation. */
    data class Rejected(val reason: String) : SubmitResult

    /** There was no answer, so the dispensation may or may not have been registered. */
    data class Unknown(val reason: String) : SubmitResult
}

/**
 * Submits an eDispensation document to the prescribing country. This will wrap the OpenNCP `submitDocument` call; for
 * now it is [DummyDispensationClient].
 */
fun interface DispensationClient {
    /** Doesn't throw: a failure is a [SubmitResult]. */
    fun submit(cda: String): SubmitResult
}

/** Accepts every dispensation without sending it anywhere. */
class DummyDispensationClient : DispensationClient {
    private val log = logger()

    override fun submit(cda: String): SubmitResult {
        log.info("Using DummyDispensationClient: the dispensation is not sent ({} characters of CDA)", cda.length)
        return SubmitResult.Accepted
    }
}
