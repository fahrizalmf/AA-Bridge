package dev.caraalink.ui

/** The head unit's own name, unless it is a factory placeholder like "test-car-brand"; the owner's name wins. */
internal fun displayCarName(custom: String?, reported: String?): String? {
    if (!custom.isNullOrBlank()) return custom.trim()
    val r = reported?.trim()
    if (r.isNullOrEmpty()) return null
    val lower = r.lowercase()
    return if (lower.contains("test") || lower.contains("car-brand") || lower == "unknown") null else r
}
