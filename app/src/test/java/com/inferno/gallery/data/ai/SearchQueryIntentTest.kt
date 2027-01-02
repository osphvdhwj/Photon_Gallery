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
        assertEquals(3, SearchQueryIntent.parse("show three girls in anime art").requestedPersonCount)
        assertEquals(3, SearchQueryIntent.parse("show 3 anime girls wearing white school uniforms").requestedPersonCount)
        assertEquals(2, SearchQueryIntent.parse("find two beautiful young women").requestedPersonCount)
        assertEquals(4, SearchQueryIntent.parse("four anime characters").requestedPersonCount)
        assertEquals(12, SearchQueryIntent.parse("twelve people at a concert").requestedPersonCount)
    }

    @Test
    fun ignoresUnsupportedOrAmbiguousCounts() {
        assertEquals(null, SearchQueryIntent.parse("several people at a park").requestedPersonCount)
        assertEquals(null, SearchQueryIntent.parse("show 25 people").requestedPersonCount)
        assertEquals(null, SearchQueryIntent.parse("3 cars").requestedPersonCount)
    }

    @Test
    fun parsesCountedNonPersonObjectsForSoftPrompting() {
        val cars = SearchQueryIntent.parse("show 3 cars on the road")
        assertEquals(3, cars.requestedObjectCount)
        assertEquals("car", cars.requestedObjectLabel)

        val dogs = SearchQueryIntent.parse("find two dogs playing")
        assertEquals(2, dogs.requestedObjectCount)
        assertEquals("dog", dogs.requestedObjectLabel)

        val buses = SearchQueryIntent.parse("show 4 buses")
        assertEquals(4, buses.requestedObjectCount)
        assertEquals("bus", buses.requestedObjectLabel)

        val puppies = SearchQueryIntent.parse("show two puppies")
        assertEquals(2, puppies.requestedObjectCount)
        assertEquals("puppy", puppies.requestedObjectLabel)

        assertEquals(null, SearchQueryIntent.parse("show several cars").requestedObjectCount)
        assertEquals(null, SearchQueryIntent.parse("show 25 cars").requestedObjectCount)
        assertEquals(null, SearchQueryIntent.parse("show 3 people").requestedObjectCount)
    }

    @Test
    fun artworkQueriesAreNotFaceCountFiltered() {
        val intent = SearchQueryIntent.parse("3 anime girls wearing white uniforms")
        assertEquals(3, intent.requestedPersonCount)
        assertTrue(intent.isArtworkQuery)
        assertFalse(SearchQueryIntent.parse("3 women at the beach").isArtworkQuery)
        assertEquals(0.5f, intent.adjustSemanticScore(0.5f, detectedFaceCount = 3), 0f)
    }

    @Test
    fun localFaceCountRerankingIsSoftAndBounded() {
        val intent = SearchQueryIntent.parse("3 people at the beach")
        assertEquals(0.518f, intent.adjustSemanticScore(0.5f, 3), 0.0001f)
        assertEquals(0.488f, intent.adjustSemanticScore(0.5f, 4), 0.0001f)
        assertEquals(0.428f, intent.adjustSemanticScore(0.5f, 20), 0.0001f)
        assertEquals(0.5f, intent.adjustSemanticScore(0.5f, null), 0f)
    }
}
