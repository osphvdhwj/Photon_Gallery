package com.inferno.gallery.data.ai

/**
 * Small, deterministic query parser for constraints that can be verified from local gallery
 * metadata. It never invents detections: person-count hints are only used when face indexing
 * has actually produced face rows for a media item.
 */
data class SearchQueryIntent(
    val requestedPersonCount: Int? = null,
    val isArtworkQuery: Boolean = false
) {
    /**
     * Soft local reranking: an exact indexed face count gets a small lift, while each
     * additional/missing detected face applies a bounded penalty. Unknown counts are untouched.
     * Artwork is deliberately excluded because face detectors are not reliable on illustrations.
     */
    fun adjustSemanticScore(baseScore: Float, detectedFaceCount: Int?): Float {
        val requested = requestedPersonCount ?: return baseScore
        if (isArtworkQuery || detectedFaceCount == null || detectedFaceCount < 0) return baseScore
        val distance = kotlin.math.abs(detectedFaceCount - requested)
        return baseScore + if (distance == 0) {
            0.018f
        } else {
            -(distance * 0.012f).coerceAtMost(0.072f)
        }
    }

    companion object {
        private val PERSON_COUNT = Regex(
            """\b(\d{1,2}|one|two|three|four|five|six|seven|eight|nine|ten|eleven|twelve)\s+(?:(?:anime|manga|young|beautiful|cute|adult|female|male|school|college|teenage)\s+){0,3}(?:people|persons?|men|women|girls?|boys?|faces?|characters?)\b""",
            RegexOption.IGNORE_CASE
        )
        private val COUNT_WORDS = mapOf(
            "one" to 1, "two" to 2, "three" to 3, "four" to 4, "five" to 5,
            "six" to 6, "seven" to 7, "eight" to 8, "nine" to 9, "ten" to 10,
            "eleven" to 11, "twelve" to 12
        )
        private val ARTWORK = Regex(
            """\b(anime|manga|cartoon|illustration|drawing|sketch|painting|comic)\b""",
            RegexOption.IGNORE_CASE
        )

        fun parse(query: String): SearchQueryIntent {
            val clean = query.trim()
            val rawCount = PERSON_COUNT.find(clean)?.groupValues?.getOrNull(1)
            val count = (rawCount?.toIntOrNull()
                ?: rawCount?.lowercase(java.util.Locale.ROOT)?.let(COUNT_WORDS::get))
                ?.takeIf { it in 1..20 }
            return SearchQueryIntent(
                requestedPersonCount = count,
                isArtworkQuery = ARTWORK.containsMatchIn(clean)
            )
        }
    }
}
