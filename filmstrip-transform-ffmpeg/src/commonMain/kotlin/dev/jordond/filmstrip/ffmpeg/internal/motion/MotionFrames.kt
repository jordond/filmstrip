package dev.jordond.filmstrip.ffmpeg.internal.motion

import dev.jordond.filmstrip.ffmpeg.internal.lowering.MotionFeed
import dev.jordond.filmstrip.ffmpeg.internal.lowering.MotionPass
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.transform.internal.MotionField
import dev.jordond.filmstrip.transform.internal.MotionLuma
import dev.jordond.filmstrip.transform.internal.NEAREST_FRAME_TIE
import dev.jordond.filmstrip.transform.internal.SHUTTER_REACH
import dev.jordond.filmstrip.transform.internal.motionField
import dev.jordond.filmstrip.transform.internal.shutterReference
import dev.jordond.filmstrip.transform.internal.shutterScale
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Executor
import kotlin.time.Duration

internal class MotionFrames(
  private val feed: MotionFeed,
  private val windowOpens: Duration,
  size: Size,
  private val pool: Executor,
) {
  private val luma = FrameLuma(feed.format, size, feed.matrix, feed.isFullRange)
  private val blur = ShutterBlur(feed.format, size)
  private val times = ArrayList<Duration>()
  private val lumas = ArrayList<CompletableFuture<MotionLuma>>()
  private var pass = feed.passes.first()

  fun open(
    frame: ByteArray,
    time: Duration,
  ) {
    val found = passAt(time)
    if (found !== pass || times.lastOrNull()?.let { it >= time } == true) {
      times.clear()
      lumas.clear()
    }
    pass = found
    while (times.size > 1 && time - times[1] > SHUTTER_REACH + NEAREST_FRAME_TIE) {
      times.removeAt(0)
      lumas.removeAt(0)
    }
    times += time
    lumas += CompletableFuture.supplyAsync({ luma.of(frame) }, pool)
  }

  fun blurred(
    frame: ByteArray,
    next: Duration?,
  ): CompletableFuture<ByteArray> {
    val shown = times.lastIndex
    val time = times[shown]
    val until = next?.takeIf { it > time && passAt(it) === pass } ?: Duration.INFINITE
    val reference = shutterReference(times, shown, pass.clipStart)
    if (reference == null || !pass.showsBetween(times.getOrNull(shown - 1), until)) {
      return lumas[shown].thenApply { frame }
    }
    val scale = shutterScale(feed.shutter, time, times[reference])
    return lumas[reference]
      .thenCombineAsync(lumas[shown], { before, after -> motionField(before, after) }, pool)
      .thenComposeAsync({ field -> blurred(frame, field, scale) }, pool)
  }

  private fun blurred(
    frame: ByteArray,
    field: MotionField,
    scale: Double,
  ): CompletableFuture<ByteArray> {
    if (!blur.movesAny(field, scale)) return CompletableFuture.completedFuture(frame)
    val into = ByteArray(frame.size)
    val bands = blur.bands(frame, field, scale, into).map { CompletableFuture.runAsync(it, pool) }
    return CompletableFuture.allOf(*bands.toTypedArray()).thenApply { into }
  }

  private fun passAt(time: Duration): MotionPass = feed.passes.lastOrNull { it.opens <= time } ?: feed.passes.first()

  private fun MotionPass.showsBetween(
    previous: Duration?,
    next: Duration,
  ): Boolean {
    val give = slack + NEAREST_FRAME_TIE * 2
    val from = maxOf(previous ?: -Duration.INFINITE, windowOpens) - give
    val found = shows.binarySearch { it.compareTo(from) }
    val first = if (found < 0) -found - 1 else found
    return first < shows.size && shows[first] <= next + give
  }
}
