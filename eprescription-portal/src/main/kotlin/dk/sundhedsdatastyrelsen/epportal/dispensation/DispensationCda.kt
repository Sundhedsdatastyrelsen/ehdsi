package dk.sundhedsdatastyrelsen.epportal.dispensation

import dk.sundhedsdatastyrelsen.epportal.lms.LmsPackage
import freemarker.template.Configuration
import freemarker.template.TemplateExceptionHandler
import java.io.StringWriter
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** The pharmacy that dispenses. */
data class Pharmacy(
    val name: String = "Testapoteket",
    /** The pharmacy's id in SOR. The default is made up. */
    val sorId: String = "000000000000000",
    val streetAddress: String = "Testvej 1",
    val postalCode: String = "2300",
    val city: String = "København S",
    val phone: String = "+4500000000",
)

/** A dispensation of a number of packages on a prescription. */
data class Dispensation(
    /** The id of the eDispensation document, unique within [DispensationCda.Config.documentIdRoot]. */
    val id: String,
    val prescription: PrescribedItem,
    val dispensed: LmsPackage,
    val numberOfPackages: Int,
    val time: Instant,
    /** The dispenser's full name. */
    val dispenserName: String,
    val pharmacy: Pharmacy,
) {
    /**
     * Whether another brand than the prescribed one was dispensed. A Danish package is seldom the very product that
     * was prescribed abroad, so this compares names.
     */
    val substituted: Boolean
        get() = !dispensed.name.trim().equals(prescription.productName?.trim(), ignoreCase = true)
}

/**
 * Builds eHDSI eDispensation documents (CDA) from a FreeMarker template, `cda-templates/dispensation.ftlx`.
 *
 * The document is "friendly": its codes are the national ones from LMS. NCP-B is expected to transcode them to the
 * eHDSI value sets when the document is submitted. That is not verified yet, see docs/dispensation-design.md.
 *
 * Template specification:
 * https://art-decor.ehdsi.eu/publication/epSOS/epsos-html-20240126T203601/tmp-2.16.840.1.113883.3.1937.777.11.10.111-2020-10-07T094007.html
 */
class DispensationCda(private val config: Config = Config()) {
    data class Config(
        /**
         * The OID that the ids of the dispensation documents are unique within.
         * TODO: The default is a placeholder that isn't registered.
         */
        val documentIdRoot: String = "1.2.208.176.7.2.123456787",
    )

    private val freemarker = Configuration(Configuration.VERSION_2_3_32).apply {
        setClassLoaderForTemplateLoading(DispensationCda::class.java.classLoader, "/cda-templates")
        defaultEncoding = "UTF-8"
        templateExceptionHandler = TemplateExceptionHandler.RETHROW_HANDLER
        logTemplateExceptions = false
    }

    fun build(dispensation: Dispensation): String {
        val nameParts = dispensation.dispenserName.trim().split(Regex("\\s+"))
        val pkg = dispensation.dispensed
        val model = mapOf(
            "d" to dispensation,
            "documentIdRoot" to config.documentIdRoot,
            "time" to timeFormat.format(dispensation.time),
            "dispenserGivenNames" to nameParts.dropLast(1),
            "dispenserFamilyName" to nameParts.last(),
            "sizeValue" to pkg.sizeValue?.toPlainString(),
            // A unit of measure is written as UCUM. Other units are countable, written as unit="1" with a text.
            "sizeUcumUnit" to ucumUnits[pkg.sizeUnitCode],
        )
        return StringWriter().also { freemarker.getTemplate("dispensation.ftlx").process(model, it) }.toString()
    }

    private companion object {
        val timeFormat: DateTimeFormatter =
            DateTimeFormatter.ofPattern("yyyyMMddHHmmssZ").withZone(ZoneId.of("Europe/Copenhagen"))

        /**
         * LMS15 package size units that are units of measure, as UCUM. A subset of the national connector's
         * `lmsPackageUnitToEhdsi.yml`, which also maps countable units to the eHDSIQuantityUnit value set.
         */
        val ucumUnits = mapOf("G" to "g", "KG" to "kg", "MG" to "mg", "ML" to "mL", "LT" to "L", "CM" to "cm")
    }
}
