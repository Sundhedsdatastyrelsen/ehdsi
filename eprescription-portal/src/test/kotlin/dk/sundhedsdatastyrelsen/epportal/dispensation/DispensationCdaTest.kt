package dk.sundhedsdatastyrelsen.epportal.dispensation

import dk.sundhedsdatastyrelsen.epportal.TestUtils
import dk.sundhedsdatastyrelsen.epportal.lms.LmsPackage
import dk.sundhedsdatastyrelsen.epportal.utils.XPathWrapper
import dk.sundhedsdatastyrelsen.epportal.utils.XmlNamespace
import dk.sundhedsdatastyrelsen.epportal.utils.XmlUtils
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.math.BigDecimal
import java.time.Instant

class DispensationCdaTest {
    private val xpath = XPathWrapper(XmlNamespace.HL7, XmlNamespace.PHARM)
    private val prescription =
        PrescribedItem.parse(TestUtils.resource("ep-l3-examples/513671704568702L3.xml")!!.readText())

    private val etindros28 = LmsPackage(
        packageNumber = "139692",
        drugId = "28105208513",
        name = "Etindros 28",
        formCode = "TABFILM",
        formText = "filmovertrukne tabletter",
        strengthText = "3+0,02 mg",
        atcCode = "G03AA12",
        atcText = "Drospirenon og ethinylestradiol",
        sizeText = "84 stk. (blister)",
        sizeValue = BigDecimal("84"),
        sizeUnitCode = "ST",
        sizeUnitText = "stk.",
        packagingCode = "BLI",
        packagingText = "Blister",
        manufacturer = "Exeltis <&> Co",
    )

    private fun dispensation(pkg: LmsPackage) = Dispensation(
        id = "b7c1f0de-0000-4000-8000-000000000001",
        prescription = prescription,
        dispensed = pkg,
        numberOfPackages = 2,
        time = Instant.parse("2026-11-15T12:30:00Z"),
        dispenserName = "Anne Marie Andersen",
        pharmacy = Pharmacy(),
    )

    private fun build(pkg: LmsPackage = etindros28) = XmlUtils.parse(DispensationCda().build(dispensation(pkg)))

    private val supply =
        "/hl7:ClinicalDocument/hl7:component/hl7:structuredBody/hl7:component/hl7:section/hl7:entry/hl7:supply"
    private val material = "$supply/hl7:product/hl7:manufacturedProduct/hl7:manufacturedMaterial"

    @Test
    fun `the prescription is read from the L3 document`() {
        assertEquals(InstanceId("1.2.208.176.7.2.2", "513671704568702"), prescription.prescriptionId)
        assertEquals(InstanceId("1.2.208.176.7.2.2", "513671704568702"), prescription.itemId)
        assertEquals("Etindros 21", prescription.productName)
        assertEquals("3+0,02 mg", prescription.strength)
        assertEquals("Film-coated tablet", prescription.formName)
        assertEquals("G03AA12", prescription.atcCode)
        assertEquals("63 stk.", prescription.packageSize)
        assertEquals(1, prescription.numberOfPackages)
        assertTrue(prescription.substitutionAllowed)
    }

    @Test
    fun `the document refers to the prescription and repeats its patient and product`() {
        val doc = build()
        fun string(expression: String) = xpath.evalString(expression, doc)

        assertEquals("60593-1", string("/hl7:ClinicalDocument/hl7:code/@code"))
        assertEquals("b7c1f0de-0000-4000-8000-000000000001", string("/hl7:ClinicalDocument/hl7:id/@extension"))
        assertEquals("20261115133000+0100", string("/hl7:ClinicalDocument/hl7:effectiveTime/@value"))
        assertEquals("2611574943", string("/hl7:ClinicalDocument/hl7:recordTarget/hl7:patientRole/hl7:id/@extension"))
        assertEquals("513671704568702", string("/hl7:ClinicalDocument/hl7:inFulfillmentOf/hl7:order/hl7:id/@extension"))
        assertEquals("1.2.208.176.7.2.2", string("/hl7:ClinicalDocument/hl7:inFulfillmentOf/hl7:order/hl7:id/@root"))
        val prescribed = "$supply/hl7:entryRelationship[@typeCode='REFR']/hl7:substanceAdministration"
        assertEquals("513671704568702", string("$prescribed/hl7:id/@extension"))
        assertEquals(
            "Etindros 21",
            string("$prescribed/hl7:consumable/hl7:manufacturedProduct/hl7:manufacturedMaterial/hl7:name"),
        )
    }

    @Test
    fun `the document has the dispensed package and the dispenser`() {
        val doc = build()
        fun string(expression: String) = xpath.evalString(expression, doc)

        assertEquals("2", string("$supply/hl7:quantity/@value"))
        assertEquals("28105208513", string("$material/hl7:code/@code"))
        assertEquals("Etindros 28", string("$material/hl7:name"))
        assertEquals("3+0,02 mg", string("$material/pharm:desc"))
        assertEquals("TABFILM", string("$material/pharm:formCode/@code"))
        assertEquals("84", string("$material/pharm:asContent/pharm:quantity/@value"))
        assertEquals("1", string("$material/pharm:asContent/pharm:quantity/@unit"))
        assertEquals("stk.", string("$material/pharm:asContent/pharm:quantity/hl7:translation/hl7:originalText"))
        assertEquals("139692", string("$material/pharm:asContent/pharm:containerPackagedProduct/pharm:code/@code"))
        assertEquals("BLI", string("$material/pharm:asContent/pharm:containerPackagedProduct/pharm:formCode/@code"))
        assertEquals(
            "G03AA12",
            string("$material/pharm:asSpecializedKind/pharm:generalizedMaterialKind/pharm:code/@code"),
        )
        // Text from LMS is escaped
        assertEquals(
            "Exeltis <&> Co",
            string("$supply/hl7:product/hl7:manufacturedProduct/hl7:manufacturerOrganization/hl7:name"),
        )

        val author = "/hl7:ClinicalDocument/hl7:author/hl7:assignedAuthor"
        assertEquals("Andersen", string("$author/hl7:assignedPerson/hl7:name/hl7:family"))
        assertEquals(listOf("Anne", "Marie"), xpath.evalStrings("$author/hl7:assignedPerson/hl7:name/hl7:given", doc))
        assertEquals("Testapoteket", string("$author/hl7:representedOrganization/hl7:name"))
    }

    @Test
    fun `a size in a unit of measure is written with a UCUM unit`() {
        val doc = build(etindros28.copy(sizeValue = BigDecimal("2.5"), sizeUnitCode = "ML", sizeUnitText = "ml"))

        assertEquals("2.5", xpath.evalString("$material/pharm:asContent/pharm:quantity/@value", doc))
        assertEquals("mL", xpath.evalString("$material/pharm:asContent/pharm:quantity/@unit", doc))
    }

    @Test
    fun `a typed package without a drug id or a varenummer has null flavors for them`() {
        val doc = build(etindros28.copy(drugId = null, packageNumber = null))

        assertEquals("UNK", xpath.evalString("$material/hl7:code/@nullFlavor", doc))
        assertEquals(
            "UNK",
            xpath.evalString("$material/pharm:asContent/pharm:containerPackagedProduct/pharm:code/@nullFlavor", doc),
        )
    }

    @Test
    fun `another brand than the prescribed one is a substitution`() {
        val substitution = "$supply/hl7:entryRelationship[@typeCode='COMP']/hl7:act/hl7:code[@code='SUBST']"

        assertTrue(xpath.evalNodes(substitution, build()).isNotEmpty())
        assertFalse(xpath.evalNodes(substitution, build(etindros28.copy(name = "Etindros 21"))).isNotEmpty())
    }
}
