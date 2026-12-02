package com.idraak.quantum.core

/**
 * Splits only explicit, spoken sequencing phrases. The caller must preflight every
 * segment before executing any step so a partially understood request is not started.
 */
internal object CommandSequenceParser {
    private val separators = Regex(
        """\\s+(?:and then|then|اور پھر|پھر|इसके बाद|उसके बाद|फिर)\\s+""",
        RegexOption.IGNORE_CASE
    )

    private const val MAX_STEPS = 4

    fun parse(raw: String): List<String>? {
        val source = raw.trim()
        if (source.isEmpty()) return null
        val steps = source.split(separators).map(String::trim)
        if (steps.size !in 2..MAX_STEPS || steps.any(String::isBlank)) return null
        if (steps.any { it.length > 240 }) return null
        return steps
    }
}
