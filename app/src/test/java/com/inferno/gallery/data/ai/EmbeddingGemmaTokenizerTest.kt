package com.inferno.gallery.data.ai

import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File

class EmbeddingGemmaTokenizerTest {

    @Test
    fun encodeQueryPreservesUnknownBytesInMixedUtf8Fallback() {
        val tokenizerFile = File.createTempFile("gemma-tokenizer", ".json")
        try {
            tokenizerFile.writeText(
                """
                {
                  "added_tokens": [
                    {"content": "<bos>", "id": 1},
                    {"content": "<unk>", "id": 0}
                  ],
                  "model": {
                    "vocab": {"<0xC3>": 2},
                    "merges": []
                  }
                }
                """.trimIndent()
            )

            val tokenizer = GemmaBpeTokenizer.fromFile(tokenizerFile, loadBpe = true)
            val encoded = tokenizer.encodeQuery("é")

            // UTF-8 for é is C3 A9. The first byte has a token; the second must
            // still occupy a token position as <unk>, rather than being discarded.
            assertEquals(2L, encoded[encoded.lastIndex - 1])
            assertEquals(0L, encoded.last())
        } finally {
            tokenizerFile.delete()
        }
    }
}
