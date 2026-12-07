package dk.sundhedsdatastyrelsen.epportal.dispensation

import dk.sundhedsdatastyrelsen.epportal.utils.XPathWrapper
import dk.sundhedsdatastyrelsen.epportal.utils.XmlNamespace
import dk.sundhedsdatastyrelsen.epportal.utils.XmlUtils
import org.w3c.dom.Node
import java.io.StringWriter
import javax.xml.transform.OutputKeys
import javax.xml.transform.TransformerFactory
import javax.xml.transform.dom.DOMSource
import javax.xml.transform.stream.StreamResult

/** An instance identifier (HL7 II). */
data class InstanceId(val root: String, val extension: String?)

/**
 * What the dispensation needs from an ePrescription (an eHDSI L3 CDA document): what was prescribed, to show next to
 * what is dispensed, and the parts that the eDispensation document refers to or repeats.
 *
 * An eHDSI ePrescription holds one prescribed item.
 */
data class PrescribedItem(
    val prescriptionId: InstanceId,
    val itemId: InstanceId,
    val productName: String?,
    val strength: String?,
    val formName: String?,
    val atcCode: String?,
    val atcName: String?,
    /** E.g. "63 stk." */
    val packageSize: String?,
    val numberOfPackages: Int?,
    /** False when the prescriber has ruled out substitution. */
    val substitutionAllowed: Boolean,
    /** The patient (`recordTarget`) as XML, which the dispensation repeats as it is. */
    val recordTargetXml: String,
    /** The prescribed product (`consumable`) as XML, which the dispensation repeats as it is. */
    val consumableXml: String,
) {
    companion object {
        private val xpath = XPathWrapper(XmlNamespace.HL7, XmlNamespace.PHARM)

        private const val SECTION = "/hl7:ClinicalDocument/hl7:component/hl7:structuredBody/hl7:component/hl7:section"
        private const val MATERIAL = "hl7:consumable/hl7:manufacturedProduct/hl7:manufacturedMaterial"

        /** @throws IllegalArgumentException if the document isn't an ePrescription with a prescribed item */
        fun parse(cda: String): PrescribedItem {
            val doc = XmlUtils.parse(cda)
            val section = requireNotNull(xpath.evalNode(SECTION, doc)) { "No section in the prescription" }
            val item = requireNotNull(xpath.evalNode("hl7:entry/hl7:substanceAdministration", section)) {
                "No prescribed item in the prescription"
            }
            val recordTarget = requireNotNull(xpath.evalNode("/hl7:ClinicalDocument/hl7:recordTarget", doc)) {
                "No patient in the prescription"
            }
            val consumable = requireNotNull(xpath.evalNode("hl7:consumable", item)) {
                "No product in the prescription"
            }
            fun string(expression: String) = xpath.evalString(expression, item).ifEmpty { null }

            val sizeValue = string("$MATERIAL/pharm:asContent/pharm:quantity/@value")
            // Countable units have unit="1" and the unit as text
            val sizeUnit = string("$MATERIAL/pharm:asContent/pharm:quantity/hl7:translation/hl7:originalText")
                ?: string("$MATERIAL/pharm:asContent/pharm:quantity/@unit")?.takeIf { it != "1" }

            return PrescribedItem(
                prescriptionId = id(requireNotNull(xpath.evalNode("hl7:id", section)) { "No prescription id" }),
                itemId = id(requireNotNull(xpath.evalNode("hl7:id", item)) { "No prescription item id" }),
                productName = string("$MATERIAL/hl7:name"),
                strength = string("$MATERIAL/pharm:desc"),
                formName = string("$MATERIAL/pharm:formCode/@displayName"),
                atcCode = string("$MATERIAL/pharm:asSpecializedKind/pharm:generalizedMaterialKind/pharm:code/@code"),
                atcName = string(
                    "$MATERIAL/pharm:asSpecializedKind/pharm:generalizedMaterialKind/pharm:code/@displayName"
                ),
                packageSize = sizeValue?.let { listOfNotNull(it, sizeUnit).joinToString(" ") },
                numberOfPackages = string("hl7:entryRelationship/hl7:supply/hl7:quantity/@value")?.toIntOrNull(),
                substitutionAllowed = string(
                    "hl7:entryRelationship/hl7:observation[hl7:code/@code='SUBST']/hl7:value/@code"
                ) != "N",
                recordTargetXml = serialize(recordTarget),
                consumableXml = serialize(consumable),
            )
        }

        private fun id(node: Node) =
            InstanceId(xpath.evalString("@root", node), xpath.evalString("@extension", node).ifEmpty { null })

        private fun serialize(node: Node): String {
            val writer = StringWriter()
            TransformerFactory.newDefaultInstance().newTransformer().run {
                setOutputProperty(OutputKeys.OMIT_XML_DECLARATION, "yes")
                transform(DOMSource(node), StreamResult(writer))
            }
            return writer.toString()
        }
    }
}
