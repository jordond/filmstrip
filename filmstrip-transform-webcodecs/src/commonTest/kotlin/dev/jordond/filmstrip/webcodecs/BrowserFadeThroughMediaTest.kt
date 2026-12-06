package dev.jordond.filmstrip.webcodecs

import dev.jordond.filmstrip.ComponentRegistry
import dev.jordond.filmstrip.ExperimentalFilmstripApi
import dev.jordond.filmstrip.codec.AudioCodec
import dev.jordond.filmstrip.codec.VideoCodec
import dev.jordond.filmstrip.color.ArgbColor
import dev.jordond.filmstrip.edit.AudioSpec
import dev.jordond.filmstrip.edit.Clip
import dev.jordond.filmstrip.edit.ClipSpeed
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.SpeedPoint
import dev.jordond.filmstrip.edit.Track
import dev.jordond.filmstrip.edit.TrackContent
import dev.jordond.filmstrip.edit.Transition
import dev.jordond.filmstrip.edit.TransitionKind
import dev.jordond.filmstrip.edit.outputSlotTime
import dev.jordond.filmstrip.effects.BuiltInEffectResolver
import dev.jordond.filmstrip.effects.color.Brightness
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.export.VideoRate
import dev.jordond.filmstrip.geometry.Fill
import dev.jordond.filmstrip.internal.SourceProber
import dev.jordond.filmstrip.internal.SourceRead
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media.MediaSink
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.media.solidMediaInfoOf
import dev.jordond.filmstrip.transform.internal.ResolveResult
import dev.jordond.filmstrip.transform.internal.dissolvedCode
import dev.jordond.filmstrip.transform.internal.heldTail
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedComposition
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedTransition
import dev.jordond.filmstrip.transform.internal.transitionProgressAt
import dev.jordond.filmstrip.webcodecs.internal.BrowserProber
import dev.jordond.filmstrip.webcodecs.internal.preview.BrowserPreview
import dev.jordond.filmstrip.webcodecs.internal.preview.toBrowserPreview
import io.kotest.assertions.withClue
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.test.runTest
import kotlin.math.abs
import kotlin.test.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

internal fun dissolvedRgb(
  from: Rgb,
  to: Rgb,
  weight: Double,
): Rgb =
  Rgb(
    dissolvedCode(from.red, to.red, weight),
    dissolvedCode(from.green, to.green, weight),
    dissolvedCode(from.blue, to.blue, weight),
  )

@OptIn(ExperimentalFilmstripApi::class)
class BrowserFadeThroughMediaTest : BrowserPreviewCase() {
  @Test
  fun theMiddleSlotOfEachHalfOfAFadeThroughReadsTheSharedMix() =
    runTest {
      val composition = joinOf()
      val (leaving, arriving) = joinEdges(resolve(composition, RATE))
      val frames = exportedFrames(composition)

      val clipA = frames.read(PURE_A)
      val colour = frames.read(leaving.slots.last)
      val clipB = frames.read(frames.size - 1)
      assertMiddle(leaving, false, clipA, colour, frames.read(middleOf(leaving)), ENCODE, "A to the colour")
      assertMiddle(arriving, true, clipB, colour, frames.read(middleOf(arriving)), ENCODE, "the colour to B")
    }

  @Test
  fun thePreviewFrameAtThoseSlotsEqualsTheExports() =
    runTest {
      val composition = joinOf()
      val (leaving, arriving) = joinEdges(resolve(composition, RATE))
      val frames = exportedFrames(composition)
      val preview = ratedPreviewOf(composition)

      try {
        val clipA = preview.read(PURE_A.toLong())
        val colour = preview.read(leaving.slots.last)
        val clipB = preview.read(frames.size - 1L)
        assertMiddle(leaving, false, clipA, colour, preview.read(middleOf(leaving)), CODE, "preview, A to the colour")
        assertMiddle(arriving, true, clipB, colour, preview.read(middleOf(arriving)), CODE, "preview, colour to B")
        listOf(leaving, arriving).forEach { edge ->
          val slot = middleOf(edge)
          val drawn = preview.read(slot)
          val written = frames.read(slot)
          withClue("slot $slot previewed $drawn where the export wrote $written") {
            drawn.isNear(written, ENCODE) shouldBe true
          }
        }
      } finally {
        preview.release()
      }
    }

  @Test
  fun aFirstClipFadesInFromTheFill() =
    runTest {
      val fade = Transition(TransitionKind.Dissolve, WINDOW)
      val composition =
        Composition(
          tracks = listOf(Track(listOf(Clip(flat(CLIP_A, FRAMES)).withTransitionIn(fade)))),
          audio = AudioSpec.Remove,
          fill = Fill.Solid(FILL),
        )
      val edge = onlyEdge(resolve(composition, RATE), arriving = true)
      val frames = exportedFrames(composition)

      val clip = frames.read(frames.size - 1)
      assertMiddle(edge, true, clip, rgbOf(FILL.argb), frames.read(middleOf(edge)), ENCODE, "the fill to the clip")
    }

  @Test
  fun aPausedEffectSwapInsideTheFadeRedrawsTheSameWeight() =
    runTest {
      val source = flat(CLIP_MID, FRAMES)
      val fade = Transition(TransitionKind.FadeThrough(TARGET), WINDOW)

      fun editOf(gain: Float) =
        Composition(
          tracks = listOf(Track(listOf(Clip(source).withTransitionIn(fade)))),
          effects = listOf(Brightness(gain)),
          audio = AudioSpec.Remove,
        )
      val dim = editOf(DIM)
      val bright = editOf(BRIGHT)
      val edge = onlyEdge(resolve(dim, RATE), arriving = true)
      val preview = ratedPreviewOf(dim)

      try {
        val target = rgbOf(TARGET.argb)
        val slot = middleOf(edge)
        val pure = edge.slots.last + 1
        val dimClip = preview.read(pure)
        assertMiddle(edge, true, dimClip, target, preview.read(slot), CODE, "before the swap")

        withClue("the swap was refused") { preview.updateParameters(resolve(bright, RATE), bright) shouldBe true }

        val brightClip = preview.read(pure)
        withClue("the swap changed no clip pixel") { (brightClip.red - dimClip.red > 2 * ENCODE) shouldBe true }
        assertMiddle(edge, true, brightClip, target, preview.read(slot), CODE, "after the swap")
      } finally {
        preview.release()
      }
    }

  @Test
  fun aFadeOverARampedClipReadsTheWeightOffTheSlot() =
    runTest {
      val ramp = ClipSpeed.Ramp(listOf(SpeedPoint(Duration.ZERO, 1.0), SpeedPoint(SLOT * FRAMES, RAMP_END)))
      val fade = Transition(TransitionKind.Dissolve, RAMP_WINDOW)
      val composition =
        Composition(
          tracks = listOf(Track(listOf(Clip(flat(CLIP_A, FRAMES), speed = ramp).withTransitionIn(fade)))),
          audio = AudioSpec.Remove,
          fill = Fill.Solid(FILL),
        )
      val plan = resolve(composition, RATE)
      val edge = onlyEdge(plan, arriving = true)
      val preview = ratedPreviewOf(composition)

      try {
        withClue("the ramp left the clip as long as it was, so it ramps nothing") {
          (
            plan.tracks
              .first()
              .clips
              .first()
              .outputDuration < SLOT * FRAMES
          ) shouldBe true
        }
        val clip = preview.read(edge.slots.last + 1)
        assertMiddle(edge, true, clip, rgbOf(FILL.argb), preview.read(middleOf(edge)), CODE, "the ramped clip")
      } finally {
        preview.release()
      }
    }

  @Test
  fun aTrailingPlainSolidHoldsTheColourAndTheFadeToItReadsTheSharedMix() =
    runTest {
      val solid = MediaSource.Solid(TARGET, SOLID_LENGTH)
      val fade = Transition(TransitionKind.Dissolve, WINDOW)
      val composition =
        Composition(
          tracks = listOf(Track(listOf(Clip(flat(CLIP_A, FRAMES)), Clip(solid).withTransitionIn(fade)))),
          audio = AudioSpec.Remove,
        )
      val edge = onlyEdge(resolveWithSolids(composition), arriving = false)
      val frames = exportedFrames(composition)

      val colour = frames.read(frames.size - 1)
      withClue("the last frame read $colour where the solid is ${rgbOf(TARGET.argb)}") {
        colour.isNear(rgbOf(TARGET.argb), ENCODE) shouldBe true
      }
      assertMiddle(edge, false, frames.read(PURE_A), colour, frames.read(middleOf(edge)), ENCODE, "A to the solid")
    }

  @Test
  fun aLastClipsDissolveToTheFillReadsTheSharedMix() =
    runTest {
      val composition = lastClipOf(TransitionKind.Dissolve)
      val edge = onlyEdge(resolve(composition, RATE), arriving = false)
      val frames = exportedFrames(composition)

      val fill = frames.read(frames.size - 1)
      withClue("the last frame read $fill where the fill is ${rgbOf(FILL.argb)}") {
        fill.isNear(rgbOf(FILL.argb), ENCODE) shouldBe true
      }
      assertMiddle(edge, false, frames.read(PURE_A), fill, frames.read(middleOf(edge)), ENCODE, "the clip to the fill")
    }

  @Test
  fun aLastClipsFadeThroughToAColourReadsTheSharedMix() =
    runTest {
      val composition = lastClipOf(TransitionKind.FadeThrough(TARGET))
      val edge = onlyEdge(resolve(composition, RATE), arriving = false)
      val frames = exportedFrames(composition)

      val colour = frames.read(frames.size - 1)
      withClue("the last frame read $colour where the colour is ${rgbOf(TARGET.argb)}") {
        colour.isNear(rgbOf(TARGET.argb), ENCODE) shouldBe true
      }
      assertMiddle(
        edge,
        false,
        frames.read(PURE_A),
        colour,
        frames.read(middleOf(edge)),
        ENCODE,
        "the clip to the colour",
      )
    }

  @Test
  fun aLastClipsFadeThroughRunningIntoAHeldTailKeepsTheColour() =
    runTest {
      val composition = lastClipOf(TransitionKind.FadeThrough(TARGET), bed = true)
      val plan = resolve(composition, RATE)
      val edge = onlyEdge(plan, arriving = false)
      val tail = plan.heldTail
      withClue("a bed longer than the clip left no held tail") { tail.isEmpty() shouldBe false }
      val frames = exportedFrames(composition)

      val colour = frames.read(frames.size - 1)
      withClue("the last held frame read $colour where the colour is ${rgbOf(TARGET.argb)}") {
        colour.isNear(rgbOf(TARGET.argb), ENCODE) shouldBe true
      }
      val held = frames.read((tail.first + tail.last) / 2)
      withClue("the middle of the held tail read $held where the colour is $colour") {
        held.isNear(colour, ENCODE) shouldBe true
      }
      assertMiddle(
        edge,
        false,
        frames.read(PURE_A),
        colour,
        frames.read(middleOf(edge)),
        ENCODE,
        "the clip to the colour",
      )
    }

  private suspend fun resolveWithSolids(composition: Composition): ResolvedComposition {
    val browser = BrowserProber()
    val prober =
      object : SourceProber {
        override suspend fun read(source: MediaSource): SourceRead =
          if (source is MediaSource.Solid) SourceRead.Read(solidMediaInfoOf(source)) else browser.read(source)
      }
    val engine =
      webCodecsExportEngine(
        components = ComponentRegistry.Builder().addEffectResolver(BuiltInEffectResolver()).build(),
        prober = prober,
      )
    return engine
      .resolve(composition, ExportSpec(videoCodec = VideoCodec.H264, frameRate = RATE))
      .shouldBeInstanceOf<ResolveResult.Resolved>()
      .composition
  }

  private suspend fun joinOf(): Composition {
    val fade = Transition(TransitionKind.FadeThrough(TARGET), WINDOW)
    return Composition(
      tracks = listOf(Track(listOf(Clip(flat(CLIP_A, FRAMES)), Clip(flat(CLIP_B, FRAMES)).withTransitionIn(fade)))),
      audio = AudioSpec.Remove,
    )
  }

  private suspend fun lastClipOf(
    kind: TransitionKind,
    bed: Boolean = false,
  ): Composition {
    val clip = Clip(flat(CLIP_A, FRAMES)).withTransitionOut(Transition(kind, WINDOW))
    val tracks =
      buildList {
        add(Track(listOf(clip)))
        if (bed) add(Track(listOf(Clip(flat(CLIP_B, BED_FRAMES))), content = TrackContent.Audio))
      }
    return Composition(tracks = tracks, audio = AudioSpec.Remove, fill = Fill.Solid(FILL))
  }

  private suspend fun flat(
    colour: Rgb,
    frames: Int,
  ): MediaSource = MediaSource.ofBytes(makeClip(WIDTH, HEIGHT, frames, RATE, colour))

  private suspend fun exportedFrames(composition: Composition): List<OutputFrame> =
    decodeFrames(outputOf(exportOf(composition, MediaSink.Uri(""), SPEC)))

  private suspend fun ratedPreviewOf(composition: Composition): BrowserPreview =
    resolve(composition, RATE).toBrowserPreview(composition)

  private suspend fun BrowserPreview.read(slot: Long): Rgb =
    frameAt(outputSlotTime(slot, RATE)).shouldNotBeNull().at(MIDDLE, MIDDLE)

  private fun List<OutputFrame>.read(slot: Long): Rgb = this[slot.toInt()].at(MIDDLE, MIDDLE)

  private fun List<OutputFrame>.read(slot: Int): Rgb = this[slot].at(MIDDLE, MIDDLE)

  private fun middleOf(edge: ResolvedTransition): Long = edge.slots.first + (edge.slots.last - edge.slots.first + 1) / 2

  private fun joinEdges(plan: ResolvedComposition): Pair<ResolvedTransition, ResolvedTransition> {
    val clips = plan.tracks.first().clips
    return clips.first().transitionOut.shouldNotBeNull() to clips.last().transitionIn.shouldNotBeNull()
  }

  private fun onlyEdge(
    plan: ResolvedComposition,
    arriving: Boolean,
  ): ResolvedTransition =
    plan.tracks
      .first()
      .clips
      .mapNotNull { if (arriving) it.transitionIn else it.transitionOut }
      .single()

  private fun assertMiddle(
    edge: ResolvedTransition,
    arriving: Boolean,
    clip: Rgb,
    colour: Rgb,
    read: Rgb,
    tolerance: Int,
    where: String,
  ) {
    val slot = middleOf(edge)
    val count = edge.slots.last - edge.slots.first + 1
    val weight = transitionProgressAt(slot, edge.slots, edge.easing)

    fun mixAt(share: Double): Rgb =
      if (arriving) dissolvedRgb(colour, clip, share) else dissolvedRgb(clip, colour, share)

    val expected = mixAt(weight)
    listOf(1.0 - weight, (slot - edge.slots.first).toDouble() / count).forEach { share ->
      withClue("$where: the fixture cannot tell weight $share from $weight") {
        (mixAt(share).distanceTo(expected) > 2 * tolerance) shouldBe true
      }
    }
    withClue("$where: slot $slot read $read where the shared mix at $weight is $expected") {
      read.isNear(expected, tolerance) shouldBe true
    }
  }

  private fun Rgb.distanceTo(other: Rgb): Int =
    maxOf(abs(red - other.red), abs(green - other.green), abs(blue - other.blue))

  private companion object {
    val RATE = FrameRate.of(25)
    val SPEC =
      ExportSpec(
        videoCodec = VideoCodec.H264,
        audioCodec = AudioCodec.None,
        videoRate = VideoRate.Fixed(MEASURING_BITRATE),
        frameRate = RATE,
      )
    val SLOT = 40.milliseconds
    val WINDOW = 400.milliseconds
    val RAMP_WINDOW = 200.milliseconds
    val SOLID_LENGTH = 800.milliseconds
    const val WIDTH = 64
    const val HEIGHT = 64
    const val FRAMES = 16
    const val BED_FRAMES = 40
    const val PURE_A = 0
    const val MIDDLE = 0.5
    const val CODE = 1
    const val ENCODE = 4
    const val DIM = 0.5f
    const val BRIGHT = 1.5f
    const val RAMP_END = 2.0
    val CLIP_A = Rgb(40, 90, 230)
    val CLIP_B = Rgb(230, 200, 40)
    val CLIP_MID = Rgb(100, 110, 120)
    val TARGET = ArgbColor(0xFFD21E96)
    val FILL = ArgbColor(0xFFC83C3C)
  }
}
