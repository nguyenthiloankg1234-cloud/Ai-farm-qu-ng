package com.example.autominingai

import android.graphics.Bitmap
import android.graphics.Rect
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions

/** OCR-based first-pass analyzer. It reports text/counter data; it does not guess unknown ore names. */
class ScreenAnalyzer {
    private val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)

    data class ScanResult(
        val mined: Int?,
        val total: Int?,
        val labels: List<LabelCandidate>,
        val allText: String
    )
    data class LabelCandidate(val text: String, val bounds: Rect)

    fun analyze(bitmap: Bitmap, callback: (ScanResult) -> Unit, onError: (Exception) -> Unit) {
        recognizer.process(InputImage.fromBitmap(bitmap, 0))
            .addOnSuccessListener { result ->
                val all = result.text
                val counter = Regex("MINED\\s*:?\\s*(\\d+)\\s*OF\\s*(\\d+)", RegexOption.IGNORE_CASE)
                    .find(all.replace('\n', ' '))
                val labels = result.textBlocks.flatMap { block -> block.lines }.mapNotNull { line ->
                    val value = line.text.trim()
                    val rect = line.boundingBox
                    if (rect != null && value.length in 2..24 && value.any { it.isLetter() } &&
                        value.matches(Regex("[A-Za-z0-9 _'-]+")) &&
                        !value.contains("MINED", true) && !value.contains("MINE THE ORE", true)) {
                        LabelCandidate(value, Rect(rect))
                    } else null
                }
                callback(ScanResult(counter?.groupValues?.get(1)?.toIntOrNull(), counter?.groupValues?.get(2)?.toIntOrNull(), labels, all))
            }
            .addOnFailureListener { onError(it) }
    }

    fun close() = recognizer.close()
}
