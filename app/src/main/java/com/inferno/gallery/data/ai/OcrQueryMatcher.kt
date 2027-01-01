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

        val rawQueryTokens = TOKEN_REGEX.findAll(normalizedQuery).map { it.value }.toList()
        val textTokenList = TOKEN_REGEX.findAll(normalizedText).map { it.value }.toList()
        if (rawQueryTokens.isEmpty() || textTokenList.isEmpty()) return false

        // Preserve exact multi-word phrases without treating a numeric prefix as a whole token
        // (for example, "500" must not match "5000").
        if (rawQueryTokens.size > 1 &&
            textTokenList.windowed(rawQueryTokens.size).any { it == rawQueryTokens }
        ) return true

        // Scripts without whitespace word boundaries need substring matching within a token.
        val containsCjk = rawQueryTokens.any { token ->
            token.any { char ->
                char.code in 0x3040..0x30FF || char.code in 0x3400..0x9FFF ||
                    char.code in 0xAC00..0xD7AF
            }
        }
        if (containsCjk && rawQueryTokens.all { queryToken ->
                textTokenList.any { textToken -> textToken.contains(queryToken) }
            }
        ) return true

        val queryTokens = rawQueryTokens
            .filter { it.length > 1 || it.all(Char::isDigit) }
            .filterNot { it in COMMAND_WORDS }
            .toSet()
        if (queryTokens.isEmpty()) return false

        val textTokens = textTokenList.toHashSet()
        return queryTokens.all { it in textTokens }
    }

    private fun normalize(value: String): String =
        Normalizer.normalize(value, Normalizer.Form.NFKC)
            .lowercase(Locale.ROOT)
            .replace(Regex("""[\p{P}\p{S}]+"""), " ")
            .replace(Regex("""\s+"""), " ")
            .trim()
}
