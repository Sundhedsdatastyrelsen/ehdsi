package dk.sundhedsdatastyrelsen.epportal.lms

import java.math.BigDecimal

/**
 * A package of a medicinal product from LMS (medicinpriser), with the drug it belongs to. A package is what a
 * pharmacist dispenses.
 *
 * A package that isn't in LMS can be typed by the pharmacist. It is described with the same fields, and only has what
 * was typed.
 */
data class LmsPackage(
    /** Varenummer, six digits with leading zeros. Always there for a package from LMS. */
    val packageNumber: String?,
    /** Always there for a package from LMS. */
    val drugId: String?,
    val name: String,
    /** LMS22 code. */
    val formCode: String?,
    val formText: String?,
    val strengthText: String?,
    val atcCode: String?,
    val atcText: String?,
    /** E.g. "63 stk. (3 x 21) (blister)". */
    val sizeText: String,
    /** Null for combination packages, where LMS has no numerical size. */
    val sizeValue: BigDecimal?,
    /** LMS15 code (unit type 4). */
    val sizeUnitCode: String?,
    val sizeUnitText: String?,
    /** LMS14 code. */
    val packagingCode: String?,
    val packagingText: String?,
    /** The marketing authorisation holder. */
    val manufacturer: String?,
) {
    /** The package described the way FMK does, e.g. "Etindros 21, filmovertrukne tabletter, 3+0,02 mg, 63 stk." */
    val description: String
        get() = listOf(name, formText, strengthText, sizeText).filter { !it.isNullOrBlank() }.joinToString(", ")
}
