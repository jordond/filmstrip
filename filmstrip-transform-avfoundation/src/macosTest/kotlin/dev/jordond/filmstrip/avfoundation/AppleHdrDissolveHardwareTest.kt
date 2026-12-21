package dev.jordond.filmstrip.avfoundation

import dev.jordond.filmstrip.ComponentRegistry
import dev.jordond.filmstrip.ExperimentalFilmstripApi
import dev.jordond.filmstrip.Filmstrip
import dev.jordond.filmstrip.avfoundation.internal.chain.videoTrack
import dev.jordond.filmstrip.avfoundation.internal.composition.AvComposition
import dev.jordond.filmstrip.avfoundation.internal.composition.toAvComposition
import dev.jordond.filmstrip.avfoundation.internal.composition.videoCompositionOutput
import dev.jordond.filmstrip.avfoundation.internal.export.AvDriver
import dev.jordond.filmstrip.avfoundation.internal.time.toCMTime
import dev.jordond.filmstrip.color.ArgbColor
import dev.jordond.filmstrip.color.authoredHdrNits
import dev.jordond.filmstrip.color.signalFromNits
import dev.jordond.filmstrip.color.signalFromTenBitCodes
import dev.jordond.filmstrip.color.tenBitCodesFromSignal
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.TransitionKind
import dev.jordond.filmstrip.edit.compositionOf
import dev.jordond.filmstrip.edit.outputSlotTime
import dev.jordond.filmstrip.effects.BuiltInEffectResolver
import dev.jordond.filmstrip.effects.geometry.crop
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.export.HdrMode
import dev.jordond.filmstrip.export.VideoRate
import dev.jordond.filmstrip.geometry.AspectRatio
import dev.jordond.filmstrip.geometry.Fill
import dev.jordond.filmstrip.geometry.Fit
import dev.jordond.filmstrip.internal.chainedProber
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media.HdrTransfer
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.test.TestScratch
import dev.jordond.filmstrip.transform.internal.ResolveResult
import dev.jordond.filmstrip.transform.internal.dissolvedCode
import dev.jordond.filmstrip.transform.internal.dissolvedHdrCodes
import dev.jordond.filmstrip.transform.internal.negotiation.TransitionAsk
import dev.jordond.filmstrip.transform.internal.negotiation.TransitionShape
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedComposition
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedTransition
import dev.jordond.filmstrip.transform.internal.transitionProgressAt
import io.kotest.assertions.withClue
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.UShortVar
import kotlinx.cinterop.get
import kotlinx.cinterop.readValue
import kotlinx.cinterop.reinterpret
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import platform.AVFoundation.AVAssetReader
import platform.AVFoundation.AVMediaTypeVideo
import platform.AVFoundation.tracksWithMediaType
import platform.CoreFoundation.CFRelease
import platform.CoreMedia.CMSampleBufferGetImageBuffer
import platform.CoreMedia.CMTimeRangeMake
import platform.CoreMedia.kCMTimePositiveInfinity
import platform.CoreVideo.CVPixelBufferGetBaseAddressOfPlane
import platform.CoreVideo.CVPixelBufferGetBytesPerRowOfPlane
import platform.CoreVideo.CVPixelBufferGetHeight
import platform.CoreVideo.CVPixelBufferGetPixelFormatType
import platform.CoreVideo.CVPixelBufferGetWidth
import platform.CoreVideo.CVPixelBufferLockBaseAddress
import platform.CoreVideo.CVPixelBufferUnlockBaseAddress
import platform.CoreVideo.kCVPixelBufferLock_ReadOnly
import platform.CoreVideo.kCVPixelFormatType_420YpCbCr10BiPlanarVideoRange
import platform.Foundation.NSFileManager
import kotlin.math.abs
import kotlin.test.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalFilmstripApi::class, ExperimentalForeignApi::class)
class AppleHdrDissolveHardwareTest {
  private val filmstrip = Filmstrip { avFoundationBackend() }

  @Test
  fun `two PQ clips dissolve in display light and fade out over the tail of the last clip`() =
    runTest(timeout = TIMEOUT) { assertDissolvesInLight(HdrTransfer.Pq) }

  @Test
  fun `two HLG clips dissolve in display light and fade out over the tail of the last clip`() =
    runTest(timeout = TIMEOUT) { assertDissolvesInLight(HdrTransfer.Hlg) }

  @Test
  fun `a PQ clip and a translucent solid dissolve in display light both ways`() =
    runTest(timeout = TIMEOUT) { assertSolidDissolvesInLight(HdrTransfer.Pq, SolidShape.Translucent) }

  @Test
  fun `an HLG clip and a translucent solid dissolve in display light both ways`() =
    runTest(timeout = TIMEOUT) { assertSolidDissolvesInLight(HdrTransfer.Hlg, SolidShape.Translucent) }

  @Test
  fun `a PQ clip and a solid with an effect dissolve in display light both ways`() =
    runTest(timeout = TIMEOUT) { assertSolidDissolvesInLight(HdrTransfer.Pq, SolidShape.WithEffect) }

  @Test
  fun `an HLG clip and a solid with an effect dissolve in display light both ways`() =
    runTest(timeout = TIMEOUT) { assertSolidDissolvesInLight(HdrTransfer.Hlg, SolidShape.WithEffect) }

  @Test
  fun `two videos on a kept hdr grade take the light kernel limit`() {
    var asked = 0
    val registry = ComponentRegistry.Builder().build()
    val driver =
      AvDriver(
        chainedProber(registry),
        registry,
        lightMixLimit = {
          asked++
          KERNEL_LIMIT
        },
      )

    driver.transitionLimit(ask(TransitionShape.BetweenVideos, hdrTransfer = HdrTransfer.Pq)) shouldBe KERNEL_LIMIT
    driver.transitionLimit(ask(TransitionShape.BetweenVideos, hdrTransfer = null)).shouldBeNull()
    driver.transitionLimit(ask(TransitionShape.WithStill, hdrTransfer = HdrTransfer.Pq)) shouldBe KERNEL_LIMIT
    driver.transitionLimit(ask(TransitionShape.WithStill, hdrTransfer = null)).shouldBeNull()
    asked shouldBe 2
  }

  private suspend fun assertDissolvesInLight(transfer: HdrTransfer) {
    val source = MediaSource.ofPath(hdrFixture(transfer))
    val colour = tenBitCodesFromSignal(transfer.signalFromNits(authoredHdrNits(COLOUR)))

    fun timeline(transitions: Boolean): Composition =
      compositionOf {
        clip(source) {
          trim(Duration.ZERO, 1.seconds)
          effects { crop(AspectRatio.Square, Fit.Crop) }
        }
        clip(source) {
          trim(Duration.ZERO, 2.seconds)
          if (transitions) {
            transitionIn(TransitionKind.Dissolve, WINDOW)
            transitionOut(TransitionKind.FadeThrough(COLOUR), TAIL)
          }
        }
        fill(Fill.Solid(FILL))
      }

    val dissolved = timeline(transitions = true)
    val into = windowOf(dissolved, out = false)
    val tail = windowOf(dissolved, out = true)
    val incomingAt = { slot: Int -> FIRST_FRAMES + slot - into.slots.first.toInt() }

    withExport(timeline(transitions = false), "$transfer-plain") { plain ->
      withExport(dissolved, "$transfer-dissolved") { read ->
        drawnByCompositor(timeline(transitions = false)) shouldBe false
        val lowered = withContext(Dispatchers.Default) { resolvedOf(dissolved).toAvComposition() }
        lowered.drawnByCompositor shouldBe true
        read.frames shouldBe plain.frames - into.slots.count()

        val middle = into.slots.first.toInt() + into.slots.count() / 2 - 1
        assertSeparated(transfer, plain.patch(middle, TOP), plain.patch(incomingAt(middle), TOP), into)

        offsetsOf(into).forEach { slot ->
          val progress = transitionProgressAt(slot.toLong(), into.slots, into.easing)
          val expected = lightMix(plain.patch(slot, TOP), plain.patch(incomingAt(slot), TOP), progress, transfer)
          assertNear(meanOf(read.patch(slot, TOP)), expected, "$transfer slot $slot dissolving at $progress")
        }

        offsetsOf(tail).forEach { slot ->
          val progress = transitionProgressAt(slot.toLong(), tail.slots, tail.easing)
          val incoming = plain.patch(incomingAt(slot), TOP)
          val expected = lightMix(incoming, incoming.map { colour }, progress, transfer)
          assertNear(meanOf(read.patch(slot, TOP)), expected, "$transfer slot $slot fading out at $progress")
        }

        val after = into.slots.last.toInt() + AFTER_OFFSET
        POINTS.forEach { point ->
          assertNear(read.at(OUTSIDE, point), plain.at(OUTSIDE, point), "$transfer outgoing slot $OUTSIDE at $point")
          assertNear(
            read.at(after, point),
            plain.at(incomingAt(after), point),
            "$transfer incoming slot $after at $point",
          )
        }

        val readback = readBack(lowered, middle)
        assertNear(readback, read.at(middle, TOP), "$transfer readback at slot $middle")
      }
    }
  }

  private enum class SolidShape { Translucent, WithEffect }

  private suspend fun assertSolidDissolvesInLight(
    transfer: HdrTransfer,
    shape: SolidShape,
  ) {
    val source = MediaSource.ofPath(hdrFixture(transfer))
    val colour = if (shape == SolidShape.Translucent) TRANSLUCENT else OPAQUE_SOLID

    fun timeline(
      solidFirst: Boolean,
      transitions: Boolean,
    ): Composition =
      compositionOf {
        fun clipSide() {
          clip(source) {
            trim(Duration.ZERO, 1.seconds)
            if (transitions && solidFirst) transitionIn(TransitionKind.Dissolve, WINDOW)
          }
        }

        fun solidSide() {
          solid(colour, 1.seconds) {
            if (shape == SolidShape.WithEffect) effects { crop(AspectRatio.Square, Fit.Contain) }
            if (transitions && !solidFirst) transitionIn(TransitionKind.Dissolve, WINDOW)
          }
        }
        if (solidFirst) {
          solidSide()
          clipSide()
        } else {
          clipSide()
          solidSide()
        }
        fill(Fill.Solid(FILL))
      }

    listOf(false, true).forEach { solidFirst ->
      val order = if (solidFirst) "solid to clip" else "clip to solid"
      val dissolved = timeline(solidFirst, transitions = true)
      val into = windowOf(dissolved, out = false)
      val incomingAt = { slot: Int -> FIRST_FRAMES + slot - into.slots.first.toInt() }

      withExport(timeline(solidFirst, transitions = false), "$transfer-$shape-$solidFirst-plain") { plain ->
        withExport(dissolved, "$transfer-$shape-$solidFirst-dissolved") { read ->
          read.frames shouldBe plain.frames - into.slots.count()

          val middle = into.slots.first.toInt() + into.slots.count() / 2 - 1
          assertSeparated(
            transfer,
            plain.patch(middle, SOLID_POINT),
            plain.patch(incomingAt(middle), SOLID_POINT),
            into,
            againstWorkingSpace = false,
          )
          offsetsOf(into).forEach { slot ->
            val progress = transitionProgressAt(slot.toLong(), into.slots, into.easing)
            val expected =
              lightMix(plain.patch(slot, SOLID_POINT), plain.patch(incomingAt(slot), SOLID_POINT), progress, transfer)
            assertNear(
              meanOf(read.patch(slot, SOLID_POINT)),
              expected,
              "$transfer $shape $order slot $slot at $progress",
            )
          }
        }
      }
    }
  }

  private fun offsetsOf(window: ResolvedTransition): List<Int> {
    val count = window.slots.count()
    return listOf(count / 4 - 1, count / 2 - 1, count * 3 / 4 - 1).map { window.slots.first.toInt() + it }
  }

  private fun assertSeparated(
    transfer: HdrTransfer,
    outgoing: List<IntArray>,
    incoming: List<IntArray>,
    window: ResolvedTransition,
    againstWorkingSpace: Boolean = true,
  ) {
    offsetsOf(window).forEach { slot ->
      val progress = transitionProgressAt(slot.toLong(), window.slots, window.easing)
      val light = lightMix(outgoing, incoming, progress, transfer)
      val signal =
        meanOf(outgoing.zip(incoming) { from, to -> IntArray(3) { dissolvedCode(from[it], to[it], progress) } })
      assertApart(light, signal, "a mix of signal codes at $progress on $transfer")
      if (transfer == HdrTransfer.Hlg && againstWorkingSpace) {
        assertApart(
          light,
          meanOf(outgoing.zip(incoming) { from, to -> workingSpaceMix(from, to, progress) }),
          "a mix in Core Image's light at $progress",
        )
      }
    }
  }

  private fun lightMix(
    from: List<IntArray>,
    to: List<IntArray>,
    progress: Double,
    transfer: HdrTransfer,
  ): IntArray = meanOf(from.zip(to) { earlier, later -> dissolvedHdrCodes(earlier, later, progress, transfer) })

  private fun meanOf(pixels: List<IntArray>): IntArray =
    IntArray(3) { channel -> ((pixels.sumOf { it[channel].toLong() } + pixels.size / 2) / pixels.size).toInt() }

  private fun workingSpaceMix(
    from: IntArray,
    to: IntArray,
    progress: Double,
  ): IntArray {
    val earlier = nitsOfHlgCodes(signalFromTenBitCodes(from[0], from[1], from[2]).toList())
    val later = nitsOfHlgCodes(signalFromTenBitCodes(to[0], to[1], to[2]).toList())
    val mixed = List(3) { (earlier[it] + (later[it] - earlier[it]) * progress).toFloat() }
    return tenBitCodesFromSignal(hlgCodesOfNits(mixed).toFloatArray())
  }

  private fun assertApart(
    light: IntArray,
    other: IntArray,
    what: String,
  ) {
    withClue("$what lands on ${other.toList()}, too near the light mix ${light.toList()} to tell apart") {
      val widest = light.indices.maxOf { abs(light[it] - other[it]) }
      (widest > 2 * HDR_CODE_TOLERANCE).shouldBeTrue()
    }
  }

  private fun assertNear(
    read: IntArray,
    expected: IntArray,
    what: String,
  ) {
    withClue("$what read ${read.toList()} against ${expected.toList()}") {
      read.indices.all { abs(read[it] - expected[it]) <= HDR_CODE_TOLERANCE }.shouldBeTrue()
    }
  }

  private fun readBack(
    lowered: AvComposition,
    slot: Int,
  ): IntArray {
    val reader = AVAssetReader.assetReaderWithAsset(lowered.composition, error = null) ?: error("no reader")
    val output = lowered.videoCompositionOutput(lowered.composition.tracksWithMediaType(AVMediaTypeVideo))
    reader.addOutput(output)
    val at = outputSlotTime(slot.toLong(), FrameRate.of(RATE))
    reader.timeRange = CMTimeRangeMake(at.toCMTime(), kCMTimePositiveInfinity.readValue())
    check(reader.startReading()) { "the readback reader would not start" }
    try {
      val sample = output.copyNextSampleBuffer() ?: error("the readback rendered no frame at $at")
      try {
        val buffer = CMSampleBufferGetImageBuffer(sample) ?: error("the readback sample has no picture")
        CVPixelBufferGetPixelFormatType(buffer) shouldBe kCVPixelFormatType_420YpCbCr10BiPlanarVideoRange
        CVPixelBufferLockBaseAddress(buffer, kCVPixelBufferLock_ReadOnly)
        try {
          val width = CVPixelBufferGetWidth(buffer).toInt()
          val x = (width * TOP.first).toInt()
          val y = (CVPixelBufferGetHeight(buffer).toInt() * TOP.second).toInt()
          val luma = CVPixelBufferGetBaseAddressOfPlane(buffer, 0u)?.reinterpret<UShortVar>() ?: error("no luma")
          val chroma = CVPixelBufferGetBaseAddressOfPlane(buffer, 1u)?.reinterpret<UShortVar>() ?: error("no chroma")
          val lumaRow = CVPixelBufferGetBytesPerRowOfPlane(buffer, 0u).toInt() / Short.SIZE_BYTES
          val chromaRow = CVPixelBufferGetBytesPerRowOfPlane(buffer, 1u).toInt() / Short.SIZE_BYTES
          val pair = (y / 2) * chromaRow + (x / 2) * 2
          return intArrayOf(
            luma[y * lumaRow + x].toInt() shr CODE_SHIFT,
            chroma[pair].toInt() shr CODE_SHIFT,
            chroma[pair + 1].toInt() shr CODE_SHIFT,
          )
        } finally {
          CVPixelBufferUnlockBaseAddress(buffer, kCVPixelBufferLock_ReadOnly)
        }
      } finally {
        CFRelease(sample)
      }
    } finally {
      reader.cancelReading()
    }
  }

  private fun ask(
    shape: TransitionShape,
    hdrTransfer: HdrTransfer?,
  ): TransitionAsk =
    TransitionAsk(TransitionKind.Dissolve, shape, drawsPicture = true, overlapsSound = false, hdrTransfer = hdrTransfer)

  private suspend fun resolvedOf(composition: Composition): ResolvedComposition =
    withContext(Dispatchers.Default) {
      val components = ComponentRegistry.Builder().addEffectResolver(BuiltInEffectResolver()).build()
      when (val result = avFoundationExportEngine(components).resolve(composition, SPEC)) {
        is ResolveResult.Refused -> error(result.error.message)
        is ResolveResult.Resolved -> result.composition
      }
    }

  private suspend fun windowOf(
    composition: Composition,
    out: Boolean,
  ): ResolvedTransition {
    val laid = resolvedOf(composition).videoTrack?.clips.orEmpty()[1]
    return checkNotNull(if (out) laid.transitionOut else laid.transitionIn)
  }

  private suspend fun drawnByCompositor(composition: Composition): Boolean =
    withContext(Dispatchers.Default) { resolvedOf(composition).toAvComposition().drawnByCompositor }

  private suspend fun withExport(
    composition: Composition,
    name: String,
    body: suspend (Read) -> Unit,
  ) {
    val path = TestScratch.directory + "filmstrip-apple-hdr-dissolve-$name.mp4"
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
    val frames: Int get() = times.size

    fun patch(
      slot: Int,
      point: Pair<Float, Float>,
    ): List<IntArray> {
      val frame = hdrFrameOf(path, times[slot]) ?: error("could not decode slot $slot of $path")
      return frame.codesAround(point.first, point.second, PROBE_RADIUS).map { it.toIntArray() }
    }

    fun at(
      slot: Int,
      point: Pair<Float, Float>,
    ): IntArray {
      val frame = hdrFrameOf(path, times[slot]) ?: error("could not decode slot $slot of $path")
      return frame.codesAt(point.first, point.second).toIntArray()
    }
  }

  private companion object {
    const val RATE = 30
    const val FIRST_FRAMES = 30
    const val HDR_CODE_TOLERANCE = 4
    const val OUTSIDE = 3
    const val PROBE_RADIUS = 2
    const val AFTER_OFFSET = 5
    const val CODE_SHIFT = 6
    const val KERNEL_LIMIT = "this device cannot compile a kernel"
    val TOP = 0.5f to 0.1f
    val SOLID_POINT = 0.5f to 0.5f
    val OPAQUE_SOLID = ArgbColor(0xFF00FF00L)
    val POINTS = listOf(TOP, 0.5f to 0.5f, 0.1f to 0.5f)
    val FILL = ArgbColor(0xFF0000FFL)
    val COLOUR = ArgbColor(0xFF00FF00L)
    val TRANSLUCENT = ArgbColor(0x80FF2000L)
    val WINDOW = 400.milliseconds
    val TAIL = 800.milliseconds
    val TIMEOUT = 5.minutes
    val SPEC =
      ExportSpec(
        heightPx = 180,
        hdr = HdrMode.KeepHdr,
        videoRate = VideoRate.Fixed(COLOR_READ_BITRATE),
      ).withFrameRate(FrameRate.of(RATE))
  }
}
