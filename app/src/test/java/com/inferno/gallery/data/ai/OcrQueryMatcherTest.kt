package com.inferno.gallery.data.ai

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OcrQueryMatcherTest {
    @Test
    fun matchesExactWordsWithoutSubstringFalsePositives() {
        assertTrue(OcrQueryMatcher.matches("car", "Car parking receipt"))
        assertFalse(OcrQueryMatcher.matches("car", "Carton packaging label"))
    }

    @Test
    fun ignoresSearchCommandWordsButRequiresMeaningfulTerms() {
        assertTrue(OcrQueryMatcher.matches("show me photos of invoice 4821", "Invoice number 4821 total 500"))
        assertFalse(OcrQueryMatcher.matches("show me photos", "random OCR text"))
        assertFalse(OcrQueryMatcher.matches("find a receipt", "unrelated document"))
    }

    @Test
    fun supportsUnicodeNormalizationAndCurrencyDigits() {
        assertTrue(OcrQueryMatcher.matches("total 500", "TOTAL: ₹500"))
        assertFalse(OcrQueryMatcher.matches("total 500", "TOTAL: ₹5000"))
        assertTrue(OcrQueryMatcher.matches("café", "Cafe\u0301 menu"))
    }

    @Test
    fun phraseMatchingHandlesNonWhitespaceScripts() {
        assertTrue(OcrQueryMatcher.matches("東京", "住所 東京都新宿区"))
        assertTrue(OcrQueryMatcher.matches("東京 新宿", "住所 東京都新宿区"))
    }
}
