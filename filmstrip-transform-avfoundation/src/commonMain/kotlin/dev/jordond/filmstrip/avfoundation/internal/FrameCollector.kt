package dev.jordond.filmstrip.avfoundation.internal

import dev.jordond.filmstrip.geometry.Size
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.useContents
import platform.CoreImage.CIImage
import platform.CoreVideo.CVPixelBufferGetDataSize
import platform.CoreVideo.CVPixelBufferRef
import kotlin.concurrent.atomics.AtomicLong
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.native.runtime.GC
import kotlin.native.runtime.NativeRuntimeApi

@OptIn(ExperimentalAtomicApi::class)
internal class FrameCollector(
  private val limitBytes: Long,
  private val collect: () -> Unit,
) {
  private val drawnBytes = AtomicLong(0L)

  fun drew(bytes: Long) {
    val total = drawnBytes.addAndFetch(bytes)
    if (total >= limitBytes && drawnBytes.compareAndSet(total, 0L)) collect()
  }

  companion object {
    private const val LIMIT_BYTES = 128L * 1024 * 1024

    @OptIn(NativeRuntimeApi::class)
    val Shared = FrameCollector(LIMIT_BYTES) { GC.schedule() }
  }
}

@OptIn(ExperimentalForeignApi::class)
internal fun CVPixelBufferRef.byteCount(): Long = CVPixelBufferGetDataSize(this).toLong()

@OptIn(ExperimentalForeignApi::class)
internal fun CIImage.byteCount(): Long =
  pixelBuffer?.byteCount() ?: extent.useContents { (size.width * size.height).toLong() * BYTES_PER_PIXEL }

internal fun Size.byteCount(): Long = width.toLong() * height * BYTES_PER_PIXEL

private const val BYTES_PER_PIXEL = 4L
