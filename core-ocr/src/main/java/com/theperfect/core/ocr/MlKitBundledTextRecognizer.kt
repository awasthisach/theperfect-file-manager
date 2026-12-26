package com.theperfect.core.ocr

import com.google.android.gms.tasks.Task
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.Text
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.TextRecognizer
import com.google.mlkit.vision.text.devanagari.DevanagariTextRecognizerOptions
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import com.theperfect.core.model.search.OcrScript
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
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
  private val activeTasks = AtomicInteger(0)
  private val closeRequested = AtomicBoolean(false)
  private val delegateClosed = AtomicBoolean(false)

  override suspend fun recognize(page: OcrPageHandle): String {
    val bitmapPage = requireNotNull(page as? OcrPageHandle.BitmapPageHandle) {
      "MlKitBundledTextRecognizer requires an Android BitmapPageHandle."
    }
    check(!closeRequested.get()) { "MlKitBundledTextRecognizer is closed." }
    activeTasks.incrementAndGet()
    if (closeRequested.get()) {
      finishTask()
      throw IllegalStateException("MlKitBundledTextRecognizer is closed.")
    }
    if (!bitmapPage.retain()) {
      finishTask()
      throw IllegalStateException("BitmapPageHandle has already been released.")
    }
    val task = try {
      val inputImage = InputImage.fromBitmap(bitmapPage.bitmap, bitmapPage.rotationDegrees)
      delegate.process(inputImage)
    } catch (t: Throwable) {
      bitmapPage.release()
      finishTask()
      throw t
    }
    val released = AtomicBoolean(false)
    fun releaseOnce() {
      if (released.compareAndSet(false, true)) {
        bitmapPage.release()
        finishTask()
      }
    }
    try {
      task.addOnCompleteListener { releaseOnce() }
    } catch (t: Throwable) {
      releaseOnce()
      throw t
    }
    val result: Text = task.awaitResult()
    return result.text
  }

  private fun finishTask() {
    if (activeTasks.decrementAndGet() == 0 && closeRequested.get()) {
      closeDelegateIfIdle()
    }
  }

  private fun closeDelegateIfIdle() {
    if (activeTasks.get() == 0 && delegateClosed.compareAndSet(false, true)) {
      delegate.close()
    }
  }

  override fun close() {
    closeRequested.set(true)
    closeDelegateIfIdle()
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
