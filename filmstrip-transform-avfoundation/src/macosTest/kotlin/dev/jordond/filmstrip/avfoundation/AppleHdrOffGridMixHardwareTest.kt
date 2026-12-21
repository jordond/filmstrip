package dev.jordond.filmstrip.avfoundation

import dev.jordond.filmstrip.ComponentRegistry
import dev.jordond.filmstrip.ExperimentalFilmstripApi
import dev.jordond.filmstrip.Filmstrip
import dev.jordond.filmstrip.avfoundation.internal.chain.videoTrack
import dev.jordond.filmstrip.avfoundation.internal.composition.AvComposition
import dev.jordond.filmstrip.avfoundation.internal.composition.toAvComposition
import dev.jordond.filmstrip.avfoundation.internal.composition.videoCompositionOutput
import dev.jordond.filmstrip.avfoundation.internal.time.toCMTime
import dev.jordond.filmstrip.avfoundation.internal.time.toDuration
import dev.jordond.filmstrip.color.ArgbColor
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.TransitionKind
import dev.jordond.filmstrip.edit.compositionOf
import dev.jordond.filmstrip.edit.outputSlotOf
import dev.jordond.filmstrip.edit.outputSlotTime
import dev.jordond.filmstrip.effects.BuiltInEffectResolver
import dev.jordond.filmstrip.effects.geometry.crop
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.export.HdrMode
import dev.jordond.filmstrip.export.VideoRate
import dev.jordond.filmstrip.geometry.AspectRatio
import dev.jordond.filmstrip.geometry.Fill
import dev.jordond.filmstrip.geometry.Fit
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media.HdrTransfer
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.test.TestScratch
import dev.jordond.filmstrip.transform.internal.ResolveResult
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedComposition
import io.kotest.assertions.withClue
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.readValue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import platform.AVFoundation.AVAssetReader
import platform.AVFoundation.AVMediaTypeVideo
import platform.AVFoundation.tracksWithMediaType
import platform.CoreFoundation.CFRelease
import platform.CoreMedia.CMSampleBufferGetImageBuffer
import platform.CoreMedia.CMSampleBufferGetPresentationTimeStamp
import platform.CoreMedia.CMTimeRangeMake
import platform.CoreMedia.kCMTimePositiveInfinity
import platform.Foundation.NSFileManager
import kotlin.math.abs
import kotlin.test.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalFilmstripApi::class, ExperimentalForeignApi::class)
class AppleHdrOffGridMixHardwareTest {
  private val filmstrip = Filmstrip { avFoundationBackend() }

  @Test
  fun `a kept PQ frame half a slot either side of a dissolve's edges is the export frame covering it`() =
    runTest(timeout = TIMEOUT) {
      val source = MediaSource.ofPath(hdrFixture(HdrTransfer.Pq))
      val edit =
        compositionOf {
          clip(source) {
            trim(Duration.ZERO, 1.seconds)
            effects { crop(AspectRatio.Square, Fit.Crop) }
          }
          clip(source) {
            trim(Duration.ZERO, 1.seconds)
            transitionIn(TransitionKind.Dissolve, WINDOW)
          }
          fill(Fill.Solid(FILL))
        }
      val resolved = resolvedOf(edit)
      val window =
        checkNotNull(
          resolved.videoTrack
            ?.clips
            .orEmpty()[1]
            .transitionIn,
        )

      withExport(edit) { read ->
        resolved.toAvComposition().drawnByCompositor shouldBe true
        assertSeparated(meanOf(read.patch(window.slots.first - 1)), meanOf(read.patch(window.slots.first)))

        listOf(window.slots.first, window.slots.last + 1).forEach { edge ->
          listOf(-JUST_UNDER_HALF_SLOT, JUST_UNDER_HALF_SLOT).forEach { offset ->
            val at = outputSlotTime(edge, RATE) + offset
            val thumbnail = resolved.toAvComposition()
            frameOf(thumbnail.composition, thumbnail.videoComposition, at)
            withClue("the thumbnail at $at") { thumbnail.chainFailure().shouldBeNull() }

            val lowered = resolved.toAvComposition()
            val (shownAt, shown) = readBack(lowered, at)
            withClue("the readback asked for $at") { lowered.chainFailure().shouldBeNull() }
            withClue("the readback asked for $at drew $shownAt") {
              ((shownAt - at).absoluteValue <= TICK).shouldBeTrue()
            }
            val covering = coveringSlot(at)
            assertNear(meanOf(shown), meanOf(read.patch(covering)), "at $at against the export at slot $covering")
          }
        }
      }
    }

  private fun coveringSlot(at: Duration): Long {
    val nearest = outputSlotOf(at, RATE)
    return if (outputSlotTime(nearest, RATE) > at) nearest - 1 else nearest
  }

  private fun readBack(
    lowered: AvComposition,
    at: Duration,
  ): Pair<Duration, List<IntArray>> {
    val reader = AVAssetReader.assetReaderWithAsset(lowered.composition, error = null) ?: error("no reader")
    val output = lowered.videoCompositionOutput(lowered.composition.tracksWithMediaType(AVMediaTypeVideo))
    reader.addOutput(output)
    reader.timeRange = CMTimeRangeMake(at.toCMTime(), kCMTimePositiveInfinity.readValue())
    check(reader.startReading()) { "the readback reader would not start" }
    try {
      val sample = output.copyNextSampleBuffer() ?: error("the readback rendered no frame at $at")
      try {
        val buffer = CMSampleBufferGetImageBuffer(sample) ?: error("the readback sample has no picture")
        val probe = buffer.hdrProbe() ?: error("the readback frame at $at could not be read")
        val shownAt = CMSampleBufferGetPresentationTimeStamp(sample).toDuration()
        return shownAt to probe.codesAround(TOP.first, TOP.second, PROBE_RADIUS).map { it.toIntArray() }
      } finally {
        CFRelease(sample)
      }
    } finally {
      reader.cancelReading()
    }
  }

  private fun meanOf(pixels: List<IntArray>): IntArray =
    IntArray(3) { channel -> ((pixels.sumOf { it[channel].toLong() } + pixels.size / 2) / pixels.size).toInt() }

  private fun assertNear(
    read: IntArray,
    expected: IntArray,
    what: String,
  ) {
    withClue("$what read ${read.toList()} against ${expected.toList()}") {
      read.indices.all { abs(read[it] - expected[it]) <= HDR_CODE_TOLERANCE }.shouldBeTrue()
    }
  }

  private fun assertSeparated(
    one: IntArray,
    other: IntArray,
  ) {
    withClue("neighbouring slots must differ by more than twice the tolerance: ${one.toList()} ${other.toList()}") {
      (one.indices.maxOf { abs(one[it] - other[it]) } > 2 * HDR_CODE_TOLERANCE).shouldBeTrue()
    }
  }

  private suspend fun resolvedOf(composition: Composition): ResolvedComposition =
    withContext(Dispatchers.Default) {
      val components = ComponentRegistry.Builder().addEffectResolver(BuiltInEffectResolver()).build()
      when (val result = avFoundationExportEngine(components).resolve(composition, SPEC)) {
        is ResolveResult.Refused -> error(result.error.message)
        is ResolveResult.Resolved -> result.composition
      }
    }

  private suspend fun withExport(
    composition: Composition,
    body: suspend (Read) -> Unit,
  ) {
    val path = TestScratch.directory + "filmstrip-apple-hdr-off-grid.mp4"
    filmstrip.exportOrFail(composition, SPEC, path)
    try {
      body(Read(path, videoSamplesOf(path).map { it.at }))
    } finally {
      NSFileManager.defaultManager.removeItemAtPath(path, error = null)
    }
  }

  private class Read(
    private val path: String,
    private val times: List<Duration>,
  ) {
    fun patch(slot: Long): List<IntArray> {
      val frame = hdrFrameOf(path, times[slot.toInt()]) ?: error("could not decode slot $slot of $path")
      return frame.codesAround(TOP.first, TOP.second, PROBE_RADIUS).map { it.toIntArray() }
    }
  }

  private companion object {
    const val HDR_CODE_TOLERANCE = 4
    const val PROBE_RADIUS = 2
    val RATE = FrameRate.of(30)
    val JUST_UNDER_HALF_SLOT: Duration = outputSlotTime(1, RATE) / 2 - 1.milliseconds
    val TICK: Duration = 1.seconds / 3600
    val TOP = 0.5f to 0.1f
    val FILL = ArgbColor(0xFF0000FFL)
    val WINDOW = 200.milliseconds
    val TIMEOUT = 5.minutes
    val SPEC =
      ExportSpec(
        heightPx = 180,
        hdr = HdrMode.KeepHdr,
        videoRate = VideoRate.Fixed(COLOR_READ_BITRATE),
      ).withFrameRate(RATE)
  }
}
