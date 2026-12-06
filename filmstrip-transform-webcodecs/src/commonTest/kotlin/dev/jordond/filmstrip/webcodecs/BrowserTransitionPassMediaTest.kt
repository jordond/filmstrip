package dev.jordond.filmstrip.webcodecs

import dev.jordond.filmstrip.ExperimentalFilmstripApi
import dev.jordond.filmstrip.color.ArgbColor
import dev.jordond.filmstrip.edit.AudioSpec
import dev.jordond.filmstrip.edit.Clip
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.OutputFrame
import dev.jordond.filmstrip.edit.Track
import dev.jordond.filmstrip.edit.Transition
import dev.jordond.filmstrip.edit.TransitionKind
import dev.jordond.filmstrip.effect.EffectSpec
import dev.jordond.filmstrip.effects.BuiltInEffectResolver
import dev.jordond.filmstrip.effects.color.Invert
import dev.jordond.filmstrip.effects.filters.FilterEffectResolver
import dev.jordond.filmstrip.effects.filters.lut.CubeLut
import dev.jordond.filmstrip.effects.filters.lut.Lut
import dev.jordond.filmstrip.effects.filters.pixel.Pixel
import dev.jordond.filmstrip.effects.geometry.Crop
import dev.jordond.filmstrip.effects.overlay.ImageOverlay
import dev.jordond.filmstrip.effects.overlay.placedOn
import dev.jordond.filmstrip.effects.overlay.rectOn
import dev.jordond.filmstrip.geometry.AspectRatio
import dev.jordond.filmstrip.geometry.Corner
import dev.jordond.filmstrip.geometry.Fill
import dev.jordond.filmstrip.geometry.Fit
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.MediaInfo
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.media.MediaSource.Solid
import dev.jordond.filmstrip.media.solidMediaInfoOf
import dev.jordond.filmstrip.motion.Easing
import dev.jordond.filmstrip.test.AuthoredColors
import dev.jordond.filmstrip.transform.internal.dissolvedCode
import dev.jordond.filmstrip.transform.internal.transitionProgressAt
import dev.jordond.filmstrip.webcodecs.BrowserPlanSupport.IMAGE
import dev.jordond.filmstrip.webcodecs.BrowserPlanSupport.PNG
import dev.jordond.filmstrip.webcodecs.internal.RenderedClip
import dev.jordond.filmstrip.webcodecs.internal.preview.readFrame
import dev.jordond.filmstrip.webcodecs.internal.render.BrowserCompositor
import dev.jordond.filmstrip.webcodecs.internal.render.TransitionSide
import dev.jordond.filmstrip.webcodecs.internal.solidSample
import io.kotest.assertions.withClue
import io.kotest.matchers.doubles.plusOrMinus
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.test.runTest
import kotlin.math.abs
import kotlin.test.Test
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalFilmstripApi::class)
class BrowserTransitionPassMediaTest {
  @Test
  fun aThirdOfTheWayInReadsTheMixAtOneThird() = runTest { assertMixAt(slots = 3, slot = 0, weight = 1.0 / 3) }

  @Test
  fun aSeventhOfTheWayInReadsTheMixAtOneSeventh() = runTest { assertMixAt(slots = 7, slot = 0, weight = 1.0 / 7) }

  @Test
  fun fiveSeventhsOfTheWayInReadsTheMixAtFiveSevenths() = runTest { assertMixAt(slots = 7, slot = 4, weight = 5.0 / 7) }

  @Test
  fun theLastSlotOfTheWindowReadsTheClipAlone() =
    runTest {
      val reads = readsOf(slots = 7, slot = 6)

      reads.mixed.isNear(reads.clip, CODE) shouldBe true
    }

  @Test
  fun aTransitionOutMixesTheFrameTowardsTheColour() =
    runTest {
      val reads = readsOf(slots = 7, slot = 2, fadesOut = true)
      val weight = reads.weight

      weight shouldBe (3.0 / 7 plusOrMinus WEIGHT_TOLERANCE)
      reads.mixed.isNear(dissolvedRgb(reads.clip, reads.fill, weight), CODE) shouldBe true
    }

  @Test
  fun theMixSitsBeforeACompositionOverlayAndAfterTheFill() =
    runTest {
      val badge = ImageOverlay(IMAGE, Corner.TopEnd)
      val reads = readsOf(slots = 7, slot = 0, effects = listOf(badge), probe = badge)

      val badgeColour = rgbOf(AuthoredColors.MID_GREEN.argb)
      assertReads(badgeColour, reads.badge, "the badge mid fade", AuthoredColors.TOLERANCE)
      val expected = dissolvedRgb(reads.fill, reads.clip, reads.weight)
      withClue("the middle read ${reads.mixed} where the mix of the two sides is $expected") {
        reads.mixed.isNear(expected, CODE) shouldBe true
      }
    }

  @Test
  fun aFadeThroughColourIsNotGradedByACompositionEffectUnderTheFill() =
    runTest {
      val reads =
        readsOf(
          slots = 7,
          slot = 2,
          fadesOut = true,
          kind = TransitionKind.FadeThrough(TARGET),
          effects = listOf(Invert()),
        )
      val target = rgbOf(TARGET.argb)
      val inverted = rgbOf(CLIP_COLOUR.argb).let { Rgb(MAX - it.red, MAX - it.green, MAX - it.blue) }

      withClue("the composition effect did not reach the clip") { reads.clip.isNear(inverted, CODE) shouldBe true }
      withClue("the colour alone read ${reads.colour} where the authored colour is $target") {
        reads.colour.isNear(target, CODE) shouldBe true
      }
      val expected = dissolvedRgb(reads.clip, target, reads.weight)
      withClue("the middle read ${reads.mixed} where the mix of the clip and the authored colour is $expected") {
        reads.mixed.isNear(expected, CODE) shouldBe true
      }
    }

  @Test
  fun aLetterboxedClipsBarFadesByTheSameFigureAsItsPicture() =
    runTest {
      val reads =
        readsOf(
          slots = 7,
          slot = 2,
          fadesOut = true,
          kind = TransitionKind.FadeThrough(TARGET),
          clipEffects = listOf(Crop(AspectRatio.Square, Fit.Contain)),
        )
      val target = rgbOf(TARGET.argb)

      withClue("the bar and the picture were the same colour, so the case reads nothing") {
        (reads.pureBar.distanceTo(reads.clip) > 2 * CODE) shouldBe true
      }
      val picture = dissolvedRgb(reads.clip, target, reads.weight)
      val bar = dissolvedRgb(reads.pureBar, target, reads.weight)
      withClue("the picture read ${reads.mixed} where the shared mix is $picture") {
        reads.mixed.isNear(picture, CODE) shouldBe true
      }
      withClue("the bar read ${reads.mixedBar} where the shared mix is $bar") {
        reads.mixedBar.isNear(bar, CODE) shouldBe true
      }
    }

  @Test
  fun twoSidesAThirdOfTheWayInReadTheSharedMix() = runTest { assertSidesAt(slots = 3, slot = 0, weight = 1.0 / 3) }

  @Test
  fun twoSidesASeventhOfTheWayInReadTheSharedMix() = runTest { assertSidesAt(slots = 7, slot = 0, weight = 1.0 / 7) }

  @Test
  fun twoSidesFiveSeventhsOfTheWayInReadTheSharedMix() =
    runTest { assertSidesAt(slots = 7, slot = 4, weight = 5.0 / 7) }

  @Test
  fun aShaderStageOnOneSideAndALutOnTheOtherEachMixAtTheirOwnFigure() =
    runTest {
      val outgoing = Clip(Solid(CLIP_COLOUR, CLIP_LENGTH), effects = listOf(Pixel(levels = 3)))
      val incoming = Clip(Solid(OTHER_COLOUR, CLIP_LENGTH), effects = listOf(Lut(LUT)))

      val reads = sidesOf(slots = 7, slot = 4, outgoing, incoming)

      withClue("the stage left its side at ${reads.outgoing}") {
        (reads.outgoing.distanceTo(rgbOf(CLIP_COLOUR.argb)) > 2 * CODE) shouldBe true
      }
      withClue("the lut left its side at ${reads.incoming}") {
        (reads.incoming.distanceTo(rgbOf(OTHER_COLOUR.argb)) > 2 * CODE) shouldBe true
      }
      assertMixed(reads, 5.0 / 7)
    }

  @Test
  fun aTranslucentSolidSideShowsTheFillThroughItAtTheSharedFigure() =
    runTest {
      val outgoing = Clip(Solid(CLIP_COLOUR, CLIP_LENGTH), effects = listOf(Invert()))
      val incoming = Clip(Solid(TRANSLUCENT, CLIP_LENGTH))

      val reads = sidesOf(slots = 7, slot = 2, outgoing, incoming)

      withClue("the translucent side hid the fill") {
        (reads.incoming.distanceTo(rgbOf(TRANSLUCENT.argb)) > 2 * CODE) shouldBe true
      }
      withClue("the translucent side hid the colour") {
        (reads.incoming.distanceTo(reads.fill) > 2 * CODE) shouldBe true
      }
      assertMixed(reads, 3.0 / 7)
    }

  @Test
  fun aTransitionOutAfterATwoSidedMixReadsTheColourAtTheMiddleOfItsTail() =
    runTest {
      val outgoing = Clip(Solid(CLIP_COLOUR, CLIP_LENGTH), effects = listOf(Invert()))
      val incoming = Clip(Solid(OTHER_COLOUR, CLIP_LENGTH), effects = listOf(Invert()))
      val tail = Transition(TransitionKind.Dissolve, SLOT * 7)

      val reads = sidesOf(slots = 7, slot = 3, outgoing, incoming, tail = tail)

      val edge = reads.tail.shouldNotBeNull()
      val weight = transitionProgressAt(edge.at, edge.slots, edge.easing)
      weight shouldBe (4.0 / 7 plusOrMinus WEIGHT_TOLERANCE)
      val expected = dissolvedRgb(reads.incoming, reads.fill, weight)
      withClue("the tail read ${edge.read} where the shared mix toward the colour is $expected") {
        edge.read.isNear(expected, CODE) shouldBe true
      }
      assertMixed(reads, 4.0 / 7)
    }

  private fun assertMixed(
    reads: SideReads,
    weight: Double,
  ) {
    val expected = dissolvedRgb(reads.outgoing, reads.incoming, reads.weight)
    val mirrored = dissolvedRgb(reads.incoming, reads.outgoing, reads.weight)

    reads.weight shouldBe (weight plusOrMinus WEIGHT_TOLERANCE)
    withClue("the sides cannot tell the mirrored weight from the right one") {
      (expected.distanceTo(mirrored) > 2 * CODE) shouldBe true
    }
    withClue(
      "the mix read ${reads.mixed} where the shared mix of ${reads.outgoing} and ${reads.incoming} is $expected",
    ) {
      reads.mixed.isNear(expected, CODE) shouldBe true
    }
  }

  private suspend fun assertSidesAt(
    slots: Int,
    slot: Int,
    weight: Double,
  ) {
    val outgoing = Clip(Solid(CLIP_COLOUR, CLIP_LENGTH), effects = listOf(Invert()))
    val incoming = Clip(Solid(OTHER_COLOUR, CLIP_LENGTH), effects = listOf(Invert()))

    assertMixed(sidesOf(slots, slot, outgoing, incoming), weight)
  }

  private suspend fun sidesOf(
    slots: Int,
    slot: Int,
    outgoing: Clip,
    incoming: Clip,
    tail: Transition? = null,
  ): SideReads {
    val first = outgoing.source as Solid
    val second = incoming.source as Solid
    val joined = incoming.withTransitionIn(Transition(TransitionKind.Dissolve, SLOT * slots))
    val composition =
      Composition(
        tracks = listOf(Track(listOf(outgoing, if (tail == null) joined else joined.withTransitionOut(tail)))),
        audio = AudioSpec.Remove,
        fill = Fill.Solid(FILL_COLOUR),
        frame = OutputFrame.Fixed(FIXED),
      )
    val infos = mapOf<MediaSource, MediaInfo>(first to solidMediaInfoOf(first), second to solidMediaInfoOf(second))
    val render = transitionLoweringOf(composition, infos, resolvers = RESOLVERS).render
    val leaving = render.clips[0]
    val arriving = render.clips[1]
    val edge = arriving.transitionIn ?: error("the plan laid no edge")
    withClue("the window covers ${edge.slots}") { (edge.slots.last - edge.slots.first + 1).toInt() shouldBe slots }
    val at = edge.slots.first + slot

    val compositor = BrowserCompositor.create(render.width, render.height, composition.fill)
    try {
      suspend fun read(
        clip: RenderedClip,
        solid: Solid,
        drawnAt: Long,
        other: TransitionSide? = null,
      ): Rgb {
        val us = render.slotUs(drawnAt)
        compositor.clip(clip)
        compositor.draw(
          solidSample(solid),
          us,
          render.compositionOverlays,
          render.compositionPasses,
          render.compositionPassesOverOverlays,
          other,
        )
        return compositor.readFrame(render, us).at(MIDDLE, MIDDLE)
      }

      val outgoingAlone = read(leaving, first, edge.slots.first - 1)
      val incomingAlone = read(arriving, second, edge.slots.last + 1)
      val fillUs = render.slotUs(0)
      compositor.drawFill(
        fillUs,
        render.compositionOverlays,
        render.compositionPasses,
        render.compositionPassesOverOverlays,
      )
      val fill = compositor.readFrame(render, fillUs).at(MIDDLE, MIDDLE)
      val mixed = read(arriving, second, at, TransitionSide(leaving, solidSample(first)))
      val tailRead =
        arriving.transitionOut?.let { out ->
          TailRead(out.slots, out.easing, out.slots.first + slot, read(arriving, second, out.slots.first + slot))
        }
      return SideReads(
        mixed,
        outgoingAlone,
        incomingAlone,
        fill,
        transitionProgressAt(at, edge.slots, edge.easing),
        tailRead,
      )
    } finally {
      compositor.release()
    }
  }

  private class TailRead(
    val slots: LongRange,
    val easing: Easing,
    val at: Long,
    val read: Rgb,
  )

  private class SideReads(
    val mixed: Rgb,
    val outgoing: Rgb,
    val incoming: Rgb,
    val fill: Rgb,
    val weight: Double,
    val tail: TailRead?,
  )

  private suspend fun assertMixAt(
    slots: Int,
    slot: Int,
    weight: Double,
  ) {
    val reads = readsOf(slots, slot)
    val expected = dissolvedRgb(reads.fill, reads.clip, reads.weight)
    val mirrored = dissolvedRgb(reads.clip, reads.fill, reads.weight)

    reads.weight shouldBe (weight plusOrMinus WEIGHT_TOLERANCE)
    withClue("the fixture cannot tell the mirrored weight from the right one") {
      (expected.distanceTo(mirrored) > 2 * CODE) shouldBe true
    }
    withClue("slot $slot of $slots read ${reads.mixed} where the shared mix is $expected") {
      reads.mixed.isNear(expected, CODE) shouldBe true
    }
  }

  private suspend fun readsOf(
    slots: Int,
    slot: Int,
    fadesOut: Boolean = false,
    effects: List<EffectSpec> = emptyList(),
    probe: ImageOverlay? = null,
    kind: TransitionKind = TransitionKind.Dissolve,
    clipEffects: List<EffectSpec> = emptyList(),
  ): Reads {
    val solid = MediaSource.Solid(CLIP_COLOUR, CLIP_LENGTH)
    val transition = Transition(kind, if (kind is TransitionKind.FadeThrough) SLOT * slots * 2 else SLOT * slots)
    val clip =
      Clip(solid, effects = clipEffects).let {
        if (fadesOut) it.withTransitionOut(transition) else it.withTransitionIn(transition)
      }
    val composition =
      Composition(
        tracks = listOf(Track(listOf(clip))),
        effects = effects,
        audio = AudioSpec.Remove,
        fill = Fill.Solid(FILL_COLOUR),
        frame = OutputFrame.Fixed(FIXED),
      )
    val lowering = transitionLoweringOf(composition, mapOf(solid to solidMediaInfoOf(solid)))
    val render = lowering.render
    val rendered = render.clips.single()
    val edge = (if (fadesOut) rendered.transitionOut else rendered.transitionIn) ?: error("the plan laid no edge")
    withClue("the window covers ${edge.slots}") { (edge.slots.last - edge.slots.first + 1).toInt() shouldBe slots }
    val at = edge.slots.first + slot

    val compositor = BrowserCompositor.create(render.width, render.height, composition.fill)
    try {
      suspend fun read(
        drawnAt: Long,
        x: Double = MIDDLE,
      ): Rgb {
        val us = render.slotUs(drawnAt)
        compositor.clip(rendered)
        compositor.draw(
          solidSample(solid),
          us,
          render.compositionOverlays,
          render.compositionPasses,
          render.compositionPassesOverOverlays,
        )
        return compositor.readFrame(render, us).at(x, MIDDLE)
      }

      val pureSlot = if (fadesOut) edge.slots.first - 1 else edge.slots.last + 1
      val badge =
        probe?.let {
          val rect = it.placedOn(FIXED, PNG).rectOn(FIXED)
          val us = render.slotUs(at)
          compositor.clip(rendered)
          compositor.draw(
            solidSample(solid),
            us,
            render.compositionOverlays,
            render.compositionPasses,
            render.compositionPassesOverOverlays,
          )
          compositor.readFrame(render, us).at(rect.middleX, rect.middleY)
        }
      val fillUs = render.slotUs(pureSlot)
      compositor.drawFill(
        fillUs,
        render.compositionOverlays,
        render.compositionPasses,
        render.compositionPassesOverOverlays,
      )
      val fill = compositor.readFrame(render, fillUs).at(MIDDLE, MIDDLE)
      return Reads(
        mixed = read(at),
        clip = read(pureSlot),
        fill = fill,
        weight = transitionProgressAt(at, edge.slots, edge.easing),
        badge = badge ?: fill,
        colour = read(edge.slots.last),
        mixedBar = read(at, BAR),
        pureBar = read(pureSlot, BAR),
      )
    } finally {
      compositor.release()
    }
  }

  private class Reads(
    val mixed: Rgb,
    val clip: Rgb,
    val fill: Rgb,
    val weight: Double,
    val badge: Rgb,
    val colour: Rgb,
    val mixedBar: Rgb,
    val pureBar: Rgb,
  )

  private fun Rgb.distanceTo(other: Rgb): Int =
    maxOf(abs(red - other.red), abs(green - other.green), abs(blue - other.blue))

  private companion object {
    val FIXED = Size(160, 90)
    val SLOT = 40.milliseconds
    val CLIP_LENGTH = 1.seconds
    val FILL_COLOUR = ArgbColor(0xFFC83C3C)
    val CLIP_COLOUR = ArgbColor(0xFF2850E6)
    val RESOLVERS = listOf(BuiltInEffectResolver(), FilterEffectResolver())
    val OTHER_COLOUR = ArgbColor(0xFFE6B428)
    val TRANSLUCENT = ArgbColor(0x80E6B428)
    val LUT =
      CubeLut.parse(
        "LUT_3D_SIZE 2\n" +
          "1 0 0\n0 0 0\n1 1 0\n0 1 0\n1 0 1\n0 0 1\n1 1 1\n0 1 1\n",
      )
    val TARGET = ArgbColor(0xFF1EC85A)
    const val BAR = 0.02
    const val MAX = 255
    const val CODE = 1
    const val MIDDLE = 0.5
    const val WEIGHT_TOLERANCE = 1e-9
  }
}
