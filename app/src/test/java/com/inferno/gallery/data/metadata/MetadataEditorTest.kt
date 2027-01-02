package com.inferno.gallery.data.metadata

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MetadataEditorTest {

    @Test
    fun emptyOptionalFieldsAreValid() {
        val errors = MetadataValidation.validate(EditableMetadata())
        assertTrue(errors.isEmpty())
    }

    @Test
    fun validCompleteEditHasNoErrors() {
        val errors = MetadataValidation.validate(
            EditableMetadata(
                title = "Sunset",
                comment = "Taken at the pier",
                creator = "Alex",
                copyright = "CC BY 4.0",
                captureDate = "2024:06:15 19:42:10",
                latitude = "48.8584",
                longitude = "2.2945"
            )
        )
        assertTrue(errors.isEmpty())
    }

    @Test
    fun captureDateFormatIsValidated() {
        assertNull(MetadataValidation.validateDate("2024:06:15 19:42:10"))
        assertNotNull(MetadataValidation.validateDate("2024-06-15 19:42:10"))
        assertNotNull(MetadataValidation.validateDate("2024:13:40 25:00:00"))
        assertNotNull(MetadataValidation.validateDate("tomorrow"))
    }

    @Test
    fun coordinatesAreRangeChecked() {
        assertNull(MetadataValidation.validateLatitude("-90"))
        assertNull(MetadataValidation.validateLatitude("90"))
        assertNotNull(MetadataValidation.validateLatitude("90.0001"))
        assertNotNull(MetadataValidation.validateLatitude("north"))
        assertNull(MetadataValidation.validateLongitude("180"))
        assertNotNull(MetadataValidation.validateLongitude("-180.5"))
        assertNotNull(MetadataValidation.validateLongitude("east"))
    }

    @Test
    fun latitudeAndLongitudeMustBeSetTogether() {
        val onlyLat = MetadataValidation.validate(EditableMetadata(latitude = "10.0"))
        assertTrue(onlyLat.containsKey(MetadataField.LONGITUDE))
        val onlyLon = MetadataValidation.validate(EditableMetadata(longitude = "10.0"))
        assertTrue(onlyLon.containsKey(MetadataField.LATITUDE))
    }

    @Test
    fun oversizedTextFieldsAreRejected() {
        val errors = MetadataValidation.validate(EditableMetadata(title = "a".repeat(1001)))
        assertTrue(errors.containsKey(MetadataField.TITLE))
    }

    @Test
    fun diffReportsOnlyChangedFields() {
        val original = EditableMetadata(title = "Old", comment = "Same", captureDate = "2024:01:01 00:00:00")
        val edited = original.copy(title = "New", latitude = "1.5", longitude = "2.5")
        val diff = MetadataDiff.changedFields(original, edited)
        assertEquals(setOf(MetadataField.TITLE, MetadataField.LATITUDE, MetadataField.LONGITUDE), diff.keys)
        assertEquals("Old" to "New", diff[MetadataField.TITLE])
        assertTrue(MetadataDiff.changedFields(original, original).isEmpty())
    }
}
