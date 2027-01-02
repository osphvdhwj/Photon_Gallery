package com.inferno.gallery.data.metadata

/** Fields that a batch edit can apply. Only selected fields change on each file. */
enum class BatchField(val label: String) {
    DESCRIPTION("Description"),
    CREATOR("Creator"),
    COPYRIGHT("Copyright"),
    KEYWORDS_ADD("Add keywords"),
    RATING("Rating"),
    LABEL("Label"),
    HEADLINE("Headline"),
    CREDIT("Credit"),
    SOURCE("Source")
}

data class BatchMetadataValues(
    val description: String = "",
    val creator: String = "",
    val copyright: String = "",
    val keywordsToAdd: String = "",
    val rating: String = "",
    val label: String = "",
    val headline: String = "",
    val credit: String = "",
    val source: String = "",
    val selected: Set<BatchField> = emptySet()
)

/**
 * Pure batch edit rules. A field is written only when its checkbox is selected.
 * Keywords are added to each file's existing keywords, never replaced.
 */
object BatchMetadataEditor {

    fun apply(original: EditableMetadata, values: BatchMetadataValues): EditableMetadata {
        val selected = values.selected
        return original.copy(
            comment = if (BatchField.DESCRIPTION in selected) values.description else original.comment,
            creator = if (BatchField.CREATOR in selected) values.creator else original.creator,
            copyright = if (BatchField.COPYRIGHT in selected) values.copyright else original.copyright,
            keywords = if (BatchField.KEYWORDS_ADD in selected) {
                MetadataKeywords.join(
                    MetadataKeywords.parse(original.keywords) + MetadataKeywords.parse(values.keywordsToAdd)
                )
            } else original.keywords,
            rating = if (BatchField.RATING in selected) values.rating.trim() else original.rating,
            label = if (BatchField.LABEL in selected) values.label else original.label,
            headline = if (BatchField.HEADLINE in selected) values.headline else original.headline,
            credit = if (BatchField.CREDIT in selected) values.credit else original.credit,
            source = if (BatchField.SOURCE in selected) values.source else original.source
        )
    }

    /** Returns true when the batch edit would change at least one supported field. */
    fun changesFile(original: EditableMetadata, values: BatchMetadataValues): Boolean =
        MetadataDiff.changedFields(original, apply(original, values)).isNotEmpty()

    fun validate(values: BatchMetadataValues): Map<BatchField, String> {
        val errors = linkedMapOf<BatchField, String>()
        if (BatchField.DESCRIPTION in values.selected && values.description.length > 4000) {
            errors[BatchField.DESCRIPTION] = "Description is too long"
        }
        if (BatchField.CREATOR in values.selected && values.creator.length > 500) {
            errors[BatchField.CREATOR] = "Creator is too long"
        }
        if (BatchField.COPYRIGHT in values.selected && values.copyright.length > 500) {
            errors[BatchField.COPYRIGHT] = "Copyright is too long"
        }
        if (BatchField.HEADLINE in values.selected && values.headline.length > 500) {
            errors[BatchField.HEADLINE] = "Headline is too long"
        }
        if (BatchField.CREDIT in values.selected && values.credit.length > 500) {
            errors[BatchField.CREDIT] = "Credit is too long"
        }
        if (BatchField.SOURCE in values.selected && values.source.length > 500) {
            errors[BatchField.SOURCE] = "Source is too long"
        }
        if (BatchField.LABEL in values.selected && values.label.length > 100) {
            errors[BatchField.LABEL] = "Label is too long"
        }
        if (BatchField.KEYWORDS_ADD in values.selected) {
            val keywords = MetadataKeywords.parse(values.keywordsToAdd)
            val probe = EditableMetadata(keywords = values.keywordsToAdd)
            if (values.keywordsToAdd.length > 4000) {
                errors[BatchField.KEYWORDS_ADD] = "Keywords are too long"
            } else if (keywords.size > 64) {
                errors[BatchField.KEYWORDS_ADD] = "Use at most 64 keywords"
            } else if (keywords.any { it.length > 250 }) {
                errors[BatchField.KEYWORDS_ADD] = "Each keyword must be 250 characters or fewer"
            } else if (MetadataValidation.validate(probe).containsKey(MetadataField.KEYWORDS)) {
                errors[BatchField.KEYWORDS_ADD] = "Keywords are too long"
            }
        }
        if (BatchField.RATING in values.selected) {
            MetadataValidation.validateRating(values.rating)?.let { errors[BatchField.RATING] = it }
        }
        return errors
    }

    fun outputExtension(mime: String?, fileName: String?): String? {
        val support = MetadataFormatAudit.detect(mime, fileName)
        return when {
            !support.exifWritable && !support.iptcXmpWritable -> null
            support.id == "png" -> "png"
            support.id == "webp" -> "webp"
            else -> "jpg"
        }
    }

    fun copyFileName(originalName: String): String {
        val dot = originalName.lastIndexOf('.')
        return if (dot > 0) {
            "${originalName.substring(0, dot)}_edited${originalName.substring(dot)}"
        } else {
            "${originalName}_edited.jpg"
        }
    }
}
