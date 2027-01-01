package com.inferno.gallery.data.ai

import kotlin.math.roundToInt

/**
 * Distribution-aware scoring and filtering for MobileCLIP2-S2 cosine similarities.
 *
 * Raw CLIP cosine similarities shift noticeably across queries (broad concepts such as "person"
 * have higher background medians than niche queries like "yellow bicycle"). Anchoring only on
 * `topScore - gap` drops legitimate matches when a single hero photo scores very high, while a
 * flat `0.145f` floor leaks up to 200 unrelated photos when the queried concept is absent.
 *
 * This scorer combines:
 * 1. An absolute floor ([MIN_ABSOLUTE_TOP_SCORE], [MIN_ITEM_FLOOR]).
 * 2. Lower-half median/quartile baseline estimation to reject flat noise clusters on absent
 *    concepts while staying safe when a common concept appears in a large share of the gallery.
 * 3. A clamped 3rd-order rank anchor to avoid collapsing the result set around one outlier.
 */
enum class SearchScorerProfile {
    CLIP,
    GEMMA2
}

object SemanticSearchScorer {

    const val MIN_ABSOLUTE_TOP_SCORE = 0.162f
    const val MIN_RESCUE_TOP_SCORE = 0.145f
    const val STRONG_ABSOLUTE_SCORE = 0.205f
    const val MIN_ITEM_FLOOR = 0.158f
    const val MAX_RESULTS = 200

    private const val GEMMA_MIN_ABSOLUTE_TOP = 0.555f
    private const val GEMMA_STRONG_ABSOLUTE = 0.635f
    private const val GEMMA_MIN_ITEM_FLOOR = 0.545f

    data class ScoredMatch(
        val mediaId: Long,
        val score: Float,
        val confidencePercent: Int
    )

    data class ScoringResult(
        val matches: List<ScoredMatch>,
        val topScore: Float,
        val threshold: Float,
        val baselineMedian: Float
    )

    /**
     * Bounded-memory collector for large on-device embedding indexes. It retains every finite
     * score as a primitive float for distribution statistics, but only the best [maxCandidates]
     * media IDs. This avoids allocating one Pair object per library item.
     */
    class Accumulator internal constructor(val maxCandidates: Int) {
        internal data class Candidate(val mediaId: Long, val score: Float, val ordinal: Long)

        internal var scores = FloatArray(1024)
        internal var size = 0
        internal var nextOrdinal = 0L
        internal val topCandidates = java.util.PriorityQueue<Candidate>(
            maxCandidates.coerceAtLeast(1),
            Comparator { a, b ->
                val byScore = a.score.compareTo(b.score)
                if (byScore != 0) byScore else b.ordinal.compareTo(a.ordinal)
            }
        )

        fun add(mediaId: Long, score: Float) {
            val ordinal = nextOrdinal++
            if (!score.isFinite()) return
            if (size == scores.size) scores = scores.copyOf(scores.size * 2)
            scores[size++] = score

            val candidate = Candidate(mediaId, score, ordinal)
            if (topCandidates.size < maxCandidates) {
                topCandidates.add(candidate)
            } else if (maxCandidates > 0) {
                val worst = topCandidates.peek()
                if (score > worst.score || (score == worst.score && ordinal < worst.ordinal)) {
                    topCandidates.poll()
                    topCandidates.add(candidate)
                }
            }
        }

        fun isEmpty(): Boolean = size == 0
    }

    fun newAccumulator(maxResults: Int = MAX_RESULTS): Accumulator =
        Accumulator(maxResults.coerceAtLeast(1))

    fun filterMatches(
        scored: List<Pair<Long, Float>>,
        query: String,
        maxResults: Int = MAX_RESULTS,
        profile: SearchScorerProfile = SearchScorerProfile.CLIP
    ): ScoringResult {
        if (maxResults <= 0) {
            val floor = if (profile == SearchScorerProfile.GEMMA2) GEMMA_MIN_ITEM_FLOOR else MIN_ITEM_FLOOR
            return ScoringResult(emptyList(), 0f, floor, 0f)
        }
        val accumulator = newAccumulator(maxResults)
        scored.forEach { (id, score) -> accumulator.add(id, score) }
        return filterMatches(accumulator, query, maxResults, profile)
    }

    fun filterMatches(
        accumulator: Accumulator,
        query: String,
        maxResults: Int = MAX_RESULTS,
        profile: SearchScorerProfile = SearchScorerProfile.CLIP
    ): ScoringResult {
        val absMinTop = if (profile == SearchScorerProfile.GEMMA2) GEMMA_MIN_ABSOLUTE_TOP else MIN_ABSOLUTE_TOP_SCORE
        val absStrong = if (profile == SearchScorerProfile.GEMMA2) GEMMA_STRONG_ABSOLUTE else STRONG_ABSOLUTE_SCORE
        val absItemFloor = if (profile == SearchScorerProfile.GEMMA2) GEMMA_MIN_ITEM_FLOOR else MIN_ITEM_FLOOR
        if (accumulator.isEmpty() || maxResults <= 0) {
            return ScoringResult(emptyList(), 0f, absItemFloor, 0f)
        }

        // A descending primitive score array gives exact median/quartile/MAD statistics
        // without retaining the full list of (Long, Float) objects.
        val sortedScores = accumulator.scores.copyOf(accumulator.size).also { it.sortDescending() }
        val n = sortedScores.size
        val topScore = sortedScores[0]
        val median = sortedScores[n / 2]
        if (topScore < absMinTop) {
            return ScoringResult(emptyList(), topScore, absMinTop, median)
        }

        val minItemFloor: Float
        if (n >= 12) {
            if (profile == SearchScorerProfile.CLIP) {
                val lowerStart = n / 2
                val lowerMed = sortedScores[(lowerStart + n - 1) / 2]
                val absDevs = FloatArray(n - lowerStart) { idx ->
                    kotlin.math.abs(sortedScores[lowerStart + idx] - lowerMed)
                }
                absDevs.sort()
                val mad = absDevs[absDevs.size / 2]
                val robustSigma = (mad * 1.4826f).coerceIn(0.010f, 0.030f)
                // The overall median may itself belong to a common positive cluster. Use
                // the lower-half median as the background reference so broad concepts remain
                // retrievable without allowing a flat noise distribution through.
                val lowerLift = topScore - lowerMed
                val requiredLowerLift = maxOf(0.045f, 2.5f * robustSigma)
                if (topScore < 0.265f && lowerLift < requiredLowerLift) {
                    val statisticalGate = maxOf(
                        MIN_ABSOLUTE_TOP_SCORE,
                        lowerMed + requiredLowerLift
                    )
                    return ScoringResult(emptyList(), topScore, statisticalGate, median)
                }
                minItemFloor = maxOf(
                    MIN_ITEM_FLOOR,
                    lowerMed + maxOf(0.020f, 1.5f * robustSigma)
                )
            } else {
                val p25Index = ((n * 3) / 4).coerceIn(0, n - 1)
                val p10Index = ((n * 9) / 10).coerceIn(p25Index, n - 1)
                val p25 = sortedScores[p25Index]
                val p10 = sortedScores[p10Index]
                val tailSpread = (p25 - p10).coerceAtLeast(0.006f)
                val tailSigma = (tailSpread / 0.607f).coerceIn(0.010f, 0.024f)
                val lowerSpread = (median - p25).coerceAtLeast(0.008f)
                val noiseSigma = if (median > 0.515f) {
                    tailSigma
                } else {
                    minOf(lowerSpread / 0.6745f, tailSigma * 1.4f).coerceIn(0.010f, 0.028f)
                }
                if (topScore < absStrong) {
                    val requiredLift = maxOf(0.028f, 2.3f * noiseSigma)
                    val statisticalGate = maxOf(absMinTop, median + requiredLift)
                    if (topScore < statisticalGate) {
                        return ScoringResult(emptyList(), topScore, statisticalGate, median)
                    }
                }
                val effectiveBaseline = minOf(median, p25 + 0.015f).coerceAtMost(0.515f)
                minItemFloor = maxOf(absItemFloor, effectiveBaseline + maxOf(0.020f, 1.6f * noiseSigma))
            }
        } else {
            val smallGalleryGate = if (profile == SearchScorerProfile.GEMMA2) {
                if (n >= 4) 0.545f else 0.535f
            } else {
                if (n >= 4) 0.172f else 0.165f
            }
            if (topScore < smallGalleryGate) {
                return ScoringResult(emptyList(), topScore, smallGalleryGate, median)
            }
            minItemFloor = absItemFloor
        }

        val tokenCount = query.trim().split(Regex("\\s+")).count { it.isNotBlank() }
        val adaptiveGap = when {
            tokenCount <= 1 -> 0.042f
            tokenCount == 2 -> 0.032f
            else -> 0.025f
        }
        val maxOutlierDrop = if (tokenCount <= 1) 0.045f else 0.035f
        val anchorScore = maxOf(sortedScores[minOf(2, sortedScores.lastIndex)], topScore - maxOutlierDrop)
        val finalThreshold = maxOf(minItemFloor, anchorScore - adaptiveGap)

        val matches = accumulator.topCandidates.asSequence()
            .filter { it.score >= finalThreshold }
            .sortedWith(compareByDescending<Accumulator.Candidate> { it.score }.thenBy { it.ordinal })
            .take(maxResults)
            .map { candidate ->
                ScoredMatch(
                    mediaId = candidate.mediaId,
                    score = candidate.score,
                    confidencePercent = calculateDisplayPercentage(
                        score = candidate.score,
                        topScore = topScore,
                        floor = finalThreshold,
                        profile = profile
                    )
                )
            }
            .toList()

        return ScoringResult(matches, topScore, finalThreshold, median)
    }

    fun calculateDisplayPercentage(
        score: Float,
        topScore: Float = 0.275f,
        floor: Float = MIN_ITEM_FLOOR,
        profile: SearchScorerProfile = SearchScorerProfile.CLIP
    ): Int {
        val low = if (profile == SearchScorerProfile.GEMMA2) 0.515f else 0.145f
        val high = if (profile == SearchScorerProfile.GEMMA2) 0.695f else 0.275f
        val absNorm = ((score - low) / (high - low)).coerceIn(0f, 1f)
        val relDenom = (topScore - floor).coerceAtLeast(0.025f)
        val relNorm = ((score - floor) / relDenom).coerceIn(0f, 1f)
        val combined = 0.55f * absNorm + 0.45f * relNorm
        return (60f + combined * 39f).roundToInt().coerceIn(60, 99)
    }
}
