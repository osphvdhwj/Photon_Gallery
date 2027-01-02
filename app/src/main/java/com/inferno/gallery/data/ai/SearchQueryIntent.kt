package com.inferno.gallery.data.ai

/**
 * Small, deterministic query parser for constraints that can be verified from local gallery
 * metadata. Person counts can rerank only when face indexing has produced face rows; object counts
 * currently add a soft text-prompt variant and are never treated as verified detections.
 */
data class SearchQueryIntent(
    val requestedPersonCount: Int? = null,
    val requestedObjectCount: Int? = null,
    val requestedObjectLabel: String? = null,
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
        private val COUNTED_OBJECT = Regex(
            """\b(\d{1,2}|one|two|three|four|five|six|seven|eight|nine|ten|eleven|twelve)\s+(cars?|vehicles?|bus|buses|trucks?|bikes?|bicycles?|motorcycles?|scooters?|dogs?|puppy|puppies|cats?|kittens|birds?|horses?|cows?|flowers?|trees?|plants?|phones?|laptops?|computers?|bottles?|cups?|chairs?|tables?|books?|bags?|shoes?|people|persons?|men|women|girls?|boys?|faces?|characters?)\b""",
            RegexOption.IGNORE_CASE
        )
        private val OBJECT_LABELS = mapOf(
            "car" to "car", "cars" to "car", "vehicle" to "vehicle", "vehicles" to "vehicle",
            "bus" to "bus", "buses" to "bus", "truck" to "truck", "trucks" to "truck",
            "bike" to "motorcycle", "bikes" to "motorcycle", "bicycle" to "bicycle", "bicycles" to "bicycle", "motorcycle" to "motorcycle",
            "motorcycles" to "motorcycle", "scooter" to "scooter", "scooters" to "scooter",
            "dog" to "dog", "dogs" to "dog", "puppy" to "puppy", "puppies" to "puppy", "cat" to "cat",
            "cats" to "cat", "kitten" to "kitten", "kittens" to "kitten", "bird" to "bird",
            "birds" to "bird", "horse" to "horse", "horses" to "horse", "cow" to "cow",
            "cows" to "cow", "flower" to "flower", "flowers" to "flower", "tree" to "tree",
            "trees" to "tree", "plant" to "plant", "plants" to "plant", "phone" to "phone",
            "phones" to "phone", "laptop" to "laptop", "laptops" to "laptop",
            "computer" to "computer", "computers" to "computer", "bottle" to "bottle",
            "bottles" to "bottle", "cup" to "cup", "cups" to "cup", "chair" to "chair",
            "chairs" to "chair", "table" to "table", "tables" to "table", "book" to "book",
            "books" to "book", "bag" to "bag", "bags" to "bag", "shoe" to "shoe", "shoes" to "shoe"
        )

        private fun parseCount(raw: String?): Int? = (raw?.toIntOrNull()
            ?: raw?.lowercase(java.util.Locale.ROOT)?.let(COUNT_WORDS::get))
            ?.takeIf { it in 1..20 }

        fun parse(query: String): SearchQueryIntent {
            val clean = query.trim()
            val rawCount = PERSON_COUNT.find(clean)?.groupValues?.getOrNull(1)
            val personCount = parseCount(rawCount)
            val objectMatch = if (personCount == null) COUNTED_OBJECT.find(clean) else null
            val objectCount = parseCount(objectMatch?.groupValues?.getOrNull(1))
            val objectLabel = objectMatch?.groupValues?.getOrNull(2)
                ?.lowercase(java.util.Locale.ROOT)
                ?.let(OBJECT_LABELS::get)
            return SearchQueryIntent(
                requestedPersonCount = personCount,
                requestedObjectCount = objectCount,
                requestedObjectLabel = objectLabel,
                isArtworkQuery = ARTWORK.containsMatchIn(clean)
            )
        }
    }
}
