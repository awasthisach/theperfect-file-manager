package com.theperfect.core.ocr

import com.google.android.gms.tasks.Task
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.Text
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.TextRecognizer
import com.google.mlkit.vision.text.devanagari.DevanagariTextRecognizerOptions
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import com.theperfect.core.model.search.OcrScript
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.suspendCancellableCoroutine

/**
 * Bundled on-device ML Kit Text Recognition v2 wrapper (OD-19).
 *
 * Uses strictly the bundled Maven artifacts (`com.google.mlkit:text-recognition` and
 * `com.google.mlkit:text-recognition-devanagari`), never Play Services runtime-downloaded models.
 */
class MlKitBundledTextRecognizer private constructor(
  override val script: OcrScript,
  private val delegate: TextRecognizer,
) : ScriptTextRecognizer {

  override val isBundledOnDevice: Boolean = true

  override suspend fun recognize(page: OcrPageHandle): String {
    val bitmapPage = requireNotNull(page as? OcrPageHandle.BitmapPageHandle) {
      "MlKitBundledTextRecognizer requires an Android BitmapPageHandle."
    }
    val inputImage = InputImage.fromBitmap(bitmapPage.bitmap, bitmapPage.rotationDegrees)
    val result: Text = delegate.process(inputImage).awaitResult()
    return result.text
  }

  override fun close() {
    delegate.close()
  }

  companion object {
    fun latin(): MlKitBundledTextRecognizer = MlKitBundledTextRecognizer(
      script = OcrScript.LATIN,
      delegate = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS),
    )

    fun devanagari(): MlKitBundledTextRecognizer = MlKitBundledTextRecognizer(
      script = OcrScript.DEVANAGARI,
      delegate = TextRecognition.getClient(DevanagariTextRecognizerOptions.Builder().build()),
    )
  }
}

private suspend fun <T> Task<T>.awaitResult(): T = suspendCancellableCoroutine { cont ->
  addOnSuccessListener { result ->
    if (cont.isActive) {
      cont.resume(result)
    }
  }
  addOnFailureListener { error ->
    if (cont.isActive) {
      cont.resumeWithException(error)
    }
  }
  addOnCanceledListener {
    if (cont.isActive) {
      cont.cancel()
    }
  }
}
