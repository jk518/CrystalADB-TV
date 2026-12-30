package com.crystaladb.tv.data

import android.content.Context
import android.net.Uri
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.Text
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

object PairOcrRecognizer {
    suspend fun recognize(context: Context, uri: Uri): PairParseResult = suspendCancellableCoroutine { cont ->
        val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
        try {
            val image = InputImage.fromFilePath(context, uri)
            recognizer.process(image)
                .addOnSuccessListener { visionText ->
                    val lines = visionText.textBlocks.flatMap { block: Text.TextBlock -> block.lines.map { l: Text.Line -> l.text } }
                    runCatching { recognizer.close() }
                    cont.resume(PairOcrParser.parseLines(lines))
                }
                .addOnFailureListener { e ->
                    runCatching { recognizer.close() }
                    cont.resumeWithException(e)
                }
        } catch (t: Throwable) {
            runCatching { recognizer.close() }
            cont.resumeWithException(t)
        }
    }
}
