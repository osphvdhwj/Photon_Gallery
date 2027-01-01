package com.inferno.gallery.data.ai

import java.text.Normalizer
import java.util.Locale

/**
 * Conservative OCR matching for semantic-search candidates.
 *
 * OCR text is noisy and substring matching short words (for example "car" in "cart") creates
 * false dual-matches. This matcher uses Unicode-normalized phrase matching first, then exact
 * token membership after removing common search-command words.
 */
object OcrQueryMatcher {
    private val TOKEN_REGEX = Regex("""[\p{L}\p{N}]+""")
    private val COMMAND_WORDS = setOf(
        "show", "find", "search", "get", "give", "me", "my", "all",
        "photo", "photos", "picture", "pictures", "pic", "pics", "image", "images",
        "of", "the", "a", "an", "and", "or", "in", "on", "at", "with", "for",
        "from", "that", "which", "containing", "contains", "where", "having"
    )

    fun matches(query: String, extractedText: String?): Boolean {
        if (query.isBlank() || extractedText.isNullOrBlank()) return false
        val normalizedQuery = normalize(query)
        val normalizedText = normalize(extractedText)
        if (normalizedQuery.isEmpty() || normalizedText.isEmpty()) return false

        // Phrase matching handles scripts and words whose tokenization is language-dependent.
        if (normalizedText.contains(normalizedQuery)) return true

        val queryTokens = TOKEN_REGEX.findAll(normalizedQuery)
            .map { it.value }
            .filter { it.length > 1 || it.all(Char::isDigit) }
            .filterNot { it in COMMAND_WORDS }
            .toSet()
        if (queryTokens.isEmpty()) return false

        val textTokens = TOKEN_REGEX.findAll(normalizedText).map { it.value }.toHashSet()
        return queryTokens.all { it in textTokens }
    }

    private fun normalize(value: String): String =
        Normalizer.normalize(value, Normalizer.Form.NFKC)
            .lowercase(Locale.ROOT)
            .replace(Regex("""[\p{P}\p{S}]+"""), " ")
            .replace(Regex("""\s+"""), " ")
            .trim()
}
