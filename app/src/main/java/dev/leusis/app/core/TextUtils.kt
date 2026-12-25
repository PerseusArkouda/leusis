package dev.leusis.app.core

import java.text.Normalizer
import java.util.Locale

object TextUtils {
    private val combiningMarksRegex = Regex("\\p{M}+")
    private val tokenSplitRegex = Regex("[^\\p{L}\\p{N}]+")

    fun stripAccents(value: String): String {
        val norm = Normalizer.normalize(value.lowercase(Locale.ROOT), Normalizer.Form.NFD)
        return norm.replace(combiningMarksRegex, "")
    }

    fun matchesSensitiveKeyword(
        label: String,
        keywords: List<String> = LeusisState.sensitiveKeywords
    ): String? {
        if (label.isBlank()) return null
        val tokenList = stripAccents(label)
            .split(tokenSplitRegex)
            .filter { it.isNotEmpty() }
        if (tokenList.isEmpty()) return null
        val normalizedTokens = tokenList.toSet()
        val paddedPhrase = " ${tokenList.joinToString(" ")} "
        return keywords.firstOrNull { kw ->
            val normTokens = stripAccents(kw)
                .split(tokenSplitRegex)
                .filter { it.isNotEmpty() }
            when (normTokens.size) {
                0 -> false
                1 -> normTokens[0] in normalizedTokens
                else -> paddedPhrase.contains(" ${normTokens.joinToString(" ")} ")
            }
        }
    }
}
