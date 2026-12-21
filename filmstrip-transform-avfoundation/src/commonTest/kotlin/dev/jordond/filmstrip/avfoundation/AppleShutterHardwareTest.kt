package dev.jordond.filmstrip.avfoundation

import dev.jordond.filmstrip.ComponentRegistry
import dev.jordond.filmstrip.ExperimentalFilmstripApi
import dev.jordond.filmstrip.avfoundation.internal.composition.AvComposition
import dev.jordond.filmstrip.avfoundation.internal.composition.compositorClass
import dev.jordond.filmstrip.avfoundation.internal.composition.toAvComposition
import dev.jordond.filmstrip.avfoundation.internal.time.toCMTime
import dev.jordond.filmstrip.edit.ClipSpeed
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.LayerPlacement
import dev.jordond.filmstrip.edit.SpeedPoint
import dev.jordond.filmstrip.edit.TrackContent
import dev.jordond.filmstrip.edit.TransitionKind
import dev.jordond.filmstrip.edit.compositionOf
import dev.jordond.filmstrip.edit.outputSlotTime
import dev.jordond.filmstrip.edit.outputSlotsOf
import dev.jordond.filmstrip.effects.BuiltInEffectResolver
import dev.jordond.filmstrip.effects.filters.FilterEffectResolver
import dev.jordond.filmstrip.effects.filters.vhs.Vhs
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.export.HdrMode
import dev.jordond.filmstrip.geometry.NormalizedRect
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media.HdrTransfer
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.test.TestScratch
import dev.jordond.filmstrip.transform.internal.ResolveResult
import dev.jordond.filmstrip.transform.internal.nearestSourceFrame
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedClip
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedComposition
import dev.jordond.filmstrip.transform.internal.shutterReference
import dev.jordond.filmstrip.transform.internal.shutterScale
import dev.jordond.filmstrip.transform.internal.sourceTimeOfSlot
import dev.jordond.filmstrip.transform.internal.transitionProgressAt
import io.kotest.assertions.withClue
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.doubles.shouldBeGreaterThan
import io.kotest.matchers.doubles.shouldBeLessThan
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.ObjCObject
import kotlinx.cinterop.objcPtr
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import platform.AVFoundation.AVMediaTypeVideo
import platform.AVFoundation.tracksWithMediaType
import platform.Foundation.NSFileManager
import kotlin.math.roundToInt
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertFailsWith
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalForeignApi::class, ExperimentalFilmstripApi::class)
class AppleShutterHardwareTest {
  private val components =
    ComponentRegistry
      .Builder()
      .addEffectResolver(BuiltInEffectResolver())
      .addEffectResolver(FilterEffectResolver())
      .addEffectResolver(OpenShutterResolver())
      .build()
  private val written = mutableListOf<String>()

  @AfterTest
  fun removeClips() {
    written.forEach { NSFileManager.defaultManager.removeItemAtPath(it, error = null) }
  }

  @Test
  fun `a clip blurs along its motion from its second frame`() =
    runTest(timeout = TIMEOUT) {
      val clip = moving("plain")

      assertBlurs(edit(clip), clip, slots = listOf(0, 1, 2, 9), sharp = listOf(0))
    }

  @Test
  fun `half a shutter leaves half the blur`() =
    runTest(timeout = TIMEOUT) {
      val clip = moving("half")

      assertBlurs(edit(clip, OpenShutter(0.5)), clip, slots = listOf(4), sharp = emptyList())
    }

  @Test
  fun `a frame is measured from the last one a sixtieth of a second back at every rate`() =
    runTest(timeout = TIMEOUT) {
      listOf(24, 60).forEach { rate ->
        val clip = moving("rate-$rate", rate = rate, step = 420f / rate)

        assertBlurs(edit(clip), clip, slots = listOf(0, 1, 5, 6), sharp = listOf(0))
      }
    }

  @Test
  fun `a trimmed clip's first frame stays sharp`() =
    runTest(timeout = TIMEOUT) {
      val clip = moving("trimmed")
      val edit =
        compositionOf {
          clip(clip.source) { trim(200.milliseconds, 600.milliseconds) }
          effects(listOf(OpenShutter()))
        }

      assertBlurs(edit, clip, slots = listOf(0, 1, 7), sharp = listOf(0))
    }

  @Test
  fun `a slowed clip keeps its blur while a frame is held`() =
    runTest(timeout = TIMEOUT) {
      val clip = moving("slowed")
      val edit =
        compositionOf {
          clip(clip.source) {
            trim(Duration.ZERO, 500.milliseconds)
            speed(0.5)
          }
          effects(listOf(OpenShutter()))
        }

      assertBlurs(edit, clip, slots = listOf(0, 3, 4, 5, 20), sharp = listOf(0))
    }

  @Test
  fun `a ramped clip blurs by its source frames`() =
    runTest(timeout = TIMEOUT) {
      val clip = moving("ramped")
      val ramp =
        ClipSpeed.Ramp(
          listOf(SpeedPoint(Duration.ZERO, 0.5), SpeedPoint(400.milliseconds, 2.0), SpeedPoint(800.milliseconds, 1.0)),
        )
      val edit =
        compositionOf {
          clip(clip.source) {
            trim(Duration.ZERO, 800.milliseconds)
            speed(ramp)
          }
          effects(listOf(OpenShutter()))
        }

      assertBlurs(edit, clip, slots = listOf(0, 3, 8, 12, 16), sharp = listOf(0))
    }

  @Test
  fun `a held tail keeps the blur of its last frame`() =
    runTest(timeout = TIMEOUT) {
      val clip = moving("tail")
      val edit =
        compositionOf {
          clip(clip.source) { trim(Duration.ZERO, 300.milliseconds) }
          track(TrackContent.Audio) {
            clip(MediaSource.ofPath(fixture("tone_bed_880.mp4"))) { trim(Duration.ZERO, 500.milliseconds) }
          }
          effects(listOf(OpenShutter()))
        }
      val graph = graphOf(edit)
      val read = picturesOf(graph, listOf(8, 12))

      assertNear(read.getValue(8), expectedAt(resolvedOf(edit).clipsOf(0).single(), 8, clip), clip, "the last frame")
      read.getValue(12).codesFrom(read.getValue(8)) shouldBe 0.0
    }

  @Test
  fun `every lap of a loop opens sharp`() =
    runTest(timeout = TIMEOUT) {
      val clip = moving("looped")
      val edit =
        compositionOf {
          track {
            looping()
            clip(clip.source) { trim(Duration.ZERO, 200.milliseconds) }
          }
          track(TrackContent.Audio) {
            clip(MediaSource.ofPath(fixture("tone_bed_880.mp4"))) { trim(Duration.ZERO, 500.milliseconds) }
          }
          effects(listOf(OpenShutter()))
        }

      assertBlurs(edit, clip, slots = listOf(0, 5, 6, 7, 12, 13), sharp = listOf(0, 6, 12))
    }

  @Test
  fun `both sides of a dissolve blur on their own`() =
    runTest(timeout = TIMEOUT) {
      val first = moving("dissolve-first")
      val second = moving("dissolve-second", step = -14f, seed = 2)
      val edit =
        compositionOf {
          clip(first.source) { trim(Duration.ZERO, 500.milliseconds) }
          clip(second.source) {
            trim(Duration.ZERO, 500.milliseconds)
            transitionIn(TransitionKind.Dissolve, 200.milliseconds)
          }
          effects(listOf(OpenShutter()))
        }
      val (out, into) = resolvedOf(edit).clipsOf(0)
      val edge = into.transitionIn.shouldNotBeNull()
      val slots = edge.slots.map { it.toInt() }
      val read = picturesOf(graphOf(edit), slots)

      slots.forEach { slot ->
        val progress = transitionProgressAt(slot.toLong(), edge.slots, edge.easing).toFloat()
        val wanted = expectedAt(out, slot, first).mixedWith(expectedAt(into, slot, second), progress)
        read.getValue(slot).codesFrom(wanted) shouldBeLessThan TOLERANCE_CODES
      }
    }

  @Test
  fun `a layer blurs apart from the clip it covers`() =
    runTest(timeout = TIMEOUT) {
      val under = moving("layer-under")
      val over = moving("layer-over", step = -14f, seed = 2)
      val edit =
        compositionOf {
          clip(under.source) { trim(Duration.ZERO, 500.milliseconds) }
          track {
            placement(LayerPlacement(NormalizedRect.Full, HALF))
            clip(over.source) { trim(100.milliseconds, 500.milliseconds) }
          }
          effects(listOf(OpenShutter()))
        }
      val resolved = resolvedOf(edit)
      val read = picturesOf(graphOf(edit), listOf(0, 5))

      listOf(0, 5).forEach { slot ->
        val wanted =
          expectedAt(resolved.clipsOf(0).single(), slot, under)
            .mixedWith(expectedAt(resolved.clipsOf(1).single(), slot, over), HALF)
        withClue("slot $slot") { read.getValue(slot).codesFrom(wanted) shouldBeLessThan TOLERANCE_CODES }
      }
    }

  @Test
  fun `only the clip under the look blurs`() =
    runTest(timeout = TIMEOUT) {
      val clip = moving("scoped")
      val edit =
        compositionOf {
          clip(clip.source) { trim(Duration.ZERO, 200.milliseconds) }
          clip(clip.source) {
            trim(400.milliseconds, 600.milliseconds)
            effects(listOf(OpenShutter()))
          }
        }

      assertBlurs(edit, clip, slots = listOf(0, 3, 5, 6, 7, 11), sharp = listOf(0, 3, 5, 6))
    }

  @Test
  fun `a turned clip blurs upright`() =
    runTest(timeout = TIMEOUT) {
      val clip = moving("turned", turned = true)
      val picture = clip.frames.first()

      withClue("the clip stands on its side") { (picture.height > picture.width) shouldBe true }
      assertBlurs(edit(clip), clip, slots = listOf(0, 5), sharp = listOf(0))
    }

  @Test
  fun `an hdr clip blurs in the codes it is tone mapped to`() =
    runTest(timeout = TIMEOUT) {
      val path = hdrFixture(HdrTransfer.Pq)
      val source = MediaSource.ofPath(path)
      val edit =
        compositionOf {
          clip(source) { trim(Duration.ZERO, 300.milliseconds) }
          effects(listOf(OpenShutter()))
        }
      val clip = Moving(source, RATE, framesOf(source, RATE, frames = 6))

      val read = picturesOf(graphOf(edit), listOf(5)).getValue(5)
      read.codesFrom(expectedAt(resolvedOf(edit).clipsOf(0).single(), 5, clip)) shouldBeLessThan TOLERANCE_CODES
    }

  @Test
  fun `a seek draws what playback draws`() =
    runTest(timeout = TIMEOUT) {
      val clip = moving("seek")
      val graph = graphOf(edit(clip))
      val slots = listOf(9, 2, 14, 1, 0)
      val played = picturesOf(graph, slots)

      slots.forEach { slot ->
        val at = outputSlotTime(slot.toLong(), FrameRate.of(RATE)).toCMTime()
        val sought =
          withContext(Dispatchers.Default) { renderedFramesOf(graph, listOf(0), at).getValue(0).picture() }
        withClue("slot $slot") { sought.codesFrom(played.getValue(slot)) shouldBe 0.0 }
      }
    }

  @Test
  fun `a still taken from the edit is blurred the same`() =
    runTest(timeout = TIMEOUT) {
      val clip = moving("still")
      val graph = graphOf(edit(clip))
      val slots = listOf(7, 1)
      val played = picturesOf(graph, slots)

      slots.forEach { slot ->
        val at = outputSlotTime(slot.toLong(), FrameRate.of(RATE))
        val taken =
          withContext(Dispatchers.Default) {
            frameOf(graph.composition, graph.videoComposition, at, inFileCodes = true).picture()
          }
        withClue("slot $slot") { taken.codesFrom(played.getValue(slot)) shouldBeLessThan TOLERANCE_CODES }
      }
    }

  @Test
  fun `a strength swaps live and none does not`() =
    runTest(timeout = TIMEOUT) {
      val clip = moving("swap")
      val graph = graphOf(edit(clip, OpenShutter(0.5)))
      val resolved = resolvedOf(edit(clip))

      graph.takesParametersOf(resolved) shouldBe true
      graph.updateParameters(resolved)
      val read = picturesOf(graph, listOf(5)).getValue(5)
      assertNear(read, expectedAt(resolved.clipsOf(0).single(), 5, clip), clip, "the swapped strength")

      val sharp = resolvedOf(compositionOf { clip(clip.source) })
      graph.takesParametersOf(sharp) shouldBe false
      assertFailsWith<IllegalArgumentException> { graph.updateParameters(sharp) }
      graphOf(compositionOf { clip(clip.source) }).takesParametersOf(resolved) shouldBe false
    }

  @Test
  fun `a shutter lays a second track and takes the compositor`() =
    runTest(timeout = TIMEOUT) {
      val clip = moving("route")
      val blurred = graphOf(edit(clip))
      val sharp = graphOf(compositionOf { clip(clip.source) })

      blurred.videoTracks() shouldBe 2
      blurred.drawsThroughCompositor() shouldBe true
      sharp.videoTracks() shouldBe 1
      sharp.drawsThroughCompositor() shouldBe false
    }

  @Test
  fun `a vhs with no motion blur lays one track`() =
    runTest(timeout = TIMEOUT) {
      val clip = moving("vhs")
      val taped = { vhs: Vhs ->
        compositionOf {
          clip(clip.source)
          effects(listOf(vhs))
        }
      }

      graphOf(taped(Vhs())).videoTracks() shouldBe 2
      graphOf(taped(Vhs(motionBlur = 0f))).videoTracks() shouldBe 1
    }

  private class Moving(
    val source: MediaSource,
    val rate: Int,
    val frames: List<ShutterPicture>,
  )

  private suspend fun moving(
    name: String,
    rate: Int = RATE,
    step: Float = 14f,
    seed: Int = 1,
    turned: Boolean = false,
  ): Moving {
    val path = TestScratch.directory + "filmstrip-shutter-$name.mp4"
    written += path
    val strip = MovingTexture(CELL_PX, seed).picture(WIDTH * 2, HEIGHT)
    withContext(Dispatchers.Default) {
      writeMovingClip(path, FRAMES, WIDTH, HEIGHT, rate, turned) { frame, x, y ->
        val column = (x - (frame * step).roundToInt()).mod(WIDTH * 2)
        val at = (y * WIDTH * 2 + column) * ShutterPicture.CHANNELS
        Triple(codeOf(strip.rgba[at]), codeOf(strip.rgba[at + 1]), codeOf(strip.rgba[at + 2]))
      }
    }
    val source = MediaSource.ofPath(path)
    return Moving(source, rate, framesOf(source, rate))
  }

  private suspend fun framesOf(
    source: MediaSource,
    rate: Int,
    frames: Int = FRAMES,
  ): List<ShutterPicture> {
    val plain =
      compositionOf {
        clip(source)
        effects(listOf(OpenShutter(BARELY_OPEN)))
      }
    val slots = 0 until frames
    val read = picturesOf(graphOf(plain, specAt(rate)), slots)
    return slots.map(read::getValue)
  }

  private fun edit(
    clip: Moving,
    shutter: OpenShutter = OpenShutter(),
  ): Composition =
    compositionOf {
      clip(clip.source)
      effects(listOf(shutter))
    }

  private suspend fun assertBlurs(
    edit: Composition,
    clip: Moving,
    slots: List<Int>,
    sharp: List<Int>,
  ) {
    val clips = resolvedOf(edit).clipsOf(0)
    val graph = graphOf(edit)
    val read = picturesOf(graph, slots)
    graph.chainFailure().shouldBeNull()
    slots.forEach { slot ->
      val laid = clips.single { slot.toLong() in outputSlotsOf(it.span, FrameRate.of(RATE)) }
      val still = clip.frames[shownAt(laid, slot, clip)]
      val expected = expectedAt(laid, slot, clip)
      withClue("slot $slot at ${clip.rate} fps") {
        if (slot in sharp) {
          expected.codesFrom(still) shouldBe 0.0
        } else {
          expected.codesFrom(still) shouldBeGreaterThan VISIBLE_CODES
        }
        read.getValue(slot).codesFrom(expected) shouldBeLessThan TOLERANCE_CODES
      }
    }
  }

  private fun assertNear(
    read: ShutterPicture,
    expected: ShutterPicture,
    clip: Moving,
    what: String,
  ) = withClue(what) {
    clip.frames.minOf { it.codesFrom(expected) } shouldBeGreaterThan VISIBLE_CODES
    read.codesFrom(expected) shouldBeLessThan TOLERANCE_CODES
  }

  private fun expectedAt(
    laid: ResolvedClip,
    slot: Int,
    clip: Moving,
  ): ShutterPicture {
    val times = timesOf(clip)
    val shown = shownAt(laid, slot, clip)
    val picture = clip.frames[shown]
    val shutter = laid.shutter ?: return picture
    val reference = shutterReference(times, shown, laid.start) ?: return picture
    return picture.blurred(
      picture.motionFrom(clip.frames[reference]),
      shutterScale(shutter, times[shown], times[reference]),
    )
  }

  private fun shownAt(
    laid: ResolvedClip,
    slot: Int,
    clip: Moving,
  ): Int =
    nearestSourceFrame(
      timesOf(clip),
      sourceTimeOfSlot(laid.start, laid.span.start, laid.speed, slot.toLong(), FrameRate.of(RATE), laid.runStart),
    ).shouldNotBeNull()

  private fun timesOf(clip: Moving): List<Duration> = clip.frames.indices.map { 1.seconds * it / clip.rate }

  private suspend fun picturesOf(
    graph: AvComposition,
    slots: Iterable<Int>,
  ): Map<Int, ShutterPicture> =
    withContext(Dispatchers.Default) { renderedFramesOf(graph, slots).mapValues { it.value.picture() } }

  private suspend fun graphOf(
    edit: Composition,
    spec: ExportSpec = specAt(RATE),
  ): AvComposition {
    val resolved = resolvedOf(edit, spec)
    return withContext(Dispatchers.Default) { resolved.toAvComposition() }
  }

  private suspend fun resolvedOf(
    edit: Composition,
    spec: ExportSpec = specAt(RATE),
  ): ResolvedComposition =
    when (val result = avFoundationExportEngine(components).resolve(edit, spec)) {
      is ResolveResult.Refused -> error(result.error.message)
      is ResolveResult.Resolved -> result.composition
    }

  private fun specAt(rate: Int) =
    ExportSpec(heightPx = null, hdr = HdrMode.ToneMapToSdr).withFrameRate(FrameRate.of(rate))

  private fun ResolvedComposition.clipsOf(track: Int): List<ResolvedClip> = tracks[track].clips

  private fun AvComposition.videoTracks(): Int = composition.tracksWithMediaType(AVMediaTypeVideo).size

  private fun AvComposition.drawsThroughCompositor(): Boolean =
    (videoComposition?.customVideoCompositorClass as? ObjCObject)?.objcPtr() ==
      (compositorClass() as ObjCObject).objcPtr()

  private fun codeOf(value: Float): Int = (value * 255f).roundToInt().coerceIn(0, 255)

  private companion object {
    val TIMEOUT = 5.minutes
    const val RATE = 30
    const val FRAMES = 30
    const val WIDTH = 320
    const val HEIGHT = 180
    const val CELL_PX = 320f / 192f
    const val HALF = 0.5f
    const val BARELY_OPEN = 1e-6
    const val VISIBLE_CODES = 1.5
    const val TOLERANCE_CODES = 0.6
  }
}
