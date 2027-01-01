package com.inferno.gallery.data.ai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchQueryIntentTest {
    @Test
    fun parsesExplicitPersonCounts() {
        assertEquals(3, SearchQueryIntent.parse("show 3 people wearing white shirts").requestedPersonCount)
        assertEquals(2, SearchQueryIntent.parse("photos of 2 girls").requestedPersonCount)
        assertEquals(4, SearchQueryIntent.parse("find 4 faces").requestedPersonCount)
    }

    @Test
    fun ignoresUnsupportedOrAmbiguousCounts() {
        assertEquals(null, SearchQueryIntent.parse("three people at a park").requestedPersonCount)
        assertEquals(null, SearchQueryIntent.parse("show 25 people").requestedPersonCount)
        assertEquals(null, SearchQueryIntent.parse("3 cars").requestedPersonCount)
    }

    @Test
    fun artworkQueriesAreNotFaceCountFiltered() {
        val intent = SearchQueryIntent.parse("3 anime girls wearing white uniforms")
        assertEquals(3, intent.requestedPersonCount)
        assertTrue(intent.isArtworkQuery)
        assertFalse(SearchQueryIntent.parse("3 women at the beach").isArtworkQuery)
    }
}
