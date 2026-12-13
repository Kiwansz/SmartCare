package com.example.smartcare

/*
 * Pure helpers for the doctor's one-page consultation form (DemoConsultationActivity, FORM mode).
 * No Android types here, so they are covered by plain unit tests.
 */

/**
 * Restores a dropdown from saved text. [options] ends with the "Others" item.
 * Returns (selected option, text for the "Others" box):
 * - blank text: nothing selected
 * - text equal to a list item (ignoring case): that item
 * - any other text (old free-text record or a typed value): "Others" plus the text
 */
internal fun resolveOption(saved: String?, options: List<String>): Pair<String?, String> {
    val value = saved?.trim().orEmpty()
    if (value.isEmpty() || options.isEmpty()) return null to ""
    val listed = options.dropLast(1).firstOrNull { it.equals(value, ignoreCase = true) }
    return if (listed != null) listed to "" else options.last() to value
}

/**
 * The text to save: the chosen item, or the typed text when "Others" was chosen.
 * Null when nothing usable was chosen or typed.
 */
internal fun chosenText(selected: String?, otherText: String, options: List<String>): String? = when {
    selected == null || selected !in options -> null
    selected == options.last() -> otherText.trim().ifEmpty { null }
    else -> selected
}

/**
 * Report category code for a chosen item. [codes] runs in the same order as [options].
 * "Others" (and anything not in the list) gives OTHER; nothing chosen gives null.
 */
internal fun categoryCode(selected: String?, options: List<String>, codes: List<String>): String? {
    if (selected == null) return null
    val index = options.indexOf(selected)
    return if (index < 0) OTHER_CATEGORY else codes.getOrNull(index) ?: OTHER_CATEGORY
}

internal const val OTHER_CATEGORY = "OTHER"

// ---- Medical certificate (MC) dropdown: No MC, 1 to 7 days, Other (8 to 30). ----

internal const val MC_LISTED_MAX = 7
internal const val MC_OTHER_MIN = 8
internal const val MC_OTHER_MAX = 30
/** Index of "Other" in the MC dropdown (0 = No MC, 1..7 = days). */
internal const val MC_OTHER_INDEX = MC_LISTED_MAX + 1

/**
 * Dropdown position for saved leave days: (option index, number for the "Other" box).
 * 0 or less gives No MC, 1 to 7 the matching item, above 7 gives Other with the number.
 */
internal fun resolveMcOption(days: Int): Pair<Int, Int?> = when {
    days <= 0 -> 0 to null
    days <= MC_LISTED_MAX -> days to null
    else -> MC_OTHER_INDEX to days
}

internal sealed interface McDays {
    data class Valid(val days: Int) : McDays
    /** "Other" chosen but the number box is empty. */
    data object Missing : McDays
    /** Not a whole number, or below 8. */
    data object Invalid : McDays
    /** Above 30: the clinic manager must be contacted, nothing is saved. */
    data object TooLong : McDays
}

/** Leave days from the dropdown position and the "Other" box. */
internal fun parseMcDays(optionIndex: Int, otherText: String): McDays {
    if (optionIndex in 0..MC_LISTED_MAX) return McDays.Valid(optionIndex)
    if (optionIndex != MC_OTHER_INDEX) return McDays.Valid(0)
    val text = otherText.trim()
    if (text.isEmpty()) return McDays.Missing
    if (text.any { it !in '0'..'9' }) return McDays.Invalid
    if (text.trimStart('0').length > 3) return McDays.TooLong
    val days = text.toInt()
    return when {
        days > MC_OTHER_MAX -> McDays.TooLong
        days < MC_OTHER_MIN -> McDays.Invalid
        else -> McDays.Valid(days)
    }
}
