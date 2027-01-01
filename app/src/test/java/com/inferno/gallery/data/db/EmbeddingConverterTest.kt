package com.inferno.gallery.data.db

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class EmbeddingConverterTest {

    private val converter = EmbeddingConverter()

    @Test
    fun roundTripsFloatVectorsUsingLittleEndianStorage() {
        val expected = floatArrayOf(0.25f, -0.5f, 1.0f, 0.0f)
        val actual = converter.toFloatArray(converter.toByteArray(expected))!!
        assertArrayEquals(expected, actual, 0f)
    }

    @Test
    fun rejectsBlobsWithPartialFloatAtEnd() {
        assertEquals(0, converter.toFloatArray(byteArrayOf(1, 2, 3, 4, 5))?.size)
    }

    @Test
    fun rejectsNonFiniteValues() {
        val bytes = ByteBuffer.allocate(8)
            .order(ByteOrder.LITTLE_ENDIAN)
            .putFloat(0.5f)
            .putFloat(Float.NaN)
            .array()
        assertEquals(0, converter.toFloatArray(bytes)?.size)
    }

    @Test
    fun preservesNullValues() {
        assertNull(converter.toFloatArray(null))
    }
}
