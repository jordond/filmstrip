package dev.jordond.filmstrip.transform.internal

import dev.jordond.filmstrip.ExperimentalFilmstripApi
import dev.jordond.filmstrip.color.ArgbColor
import dev.jordond.filmstrip.edit.AudioCrossfade
import dev.jordond.filmstrip.edit.AudioSpec
import dev.jordond.filmstrip.edit.Clip
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.LayerPlacement
import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.edit.Track
import dev.jordond.filmstrip.edit.TrackContent
import dev.jordond.filmstrip.edit.Transition
import dev.jordond.filmstrip.edit.TransitionKind
import dev.jordond.filmstrip.effect.EffectId
import dev.jordond.filmstrip.effect.EffectIds
import dev.jordond.filmstrip.effect.EffectSpec
import dev.jordond.filmstrip.effects.BuiltInEffectResolver
import dev.jordond.filmstrip.effects.color.Brightness
import dev.jordond.filmstrip.effects.color.ColorMatrix
import dev.jordond.filmstrip.effects.color.HueRotate
import dev.jordond.filmstrip.effects.filters.vhs.Vhs
import dev.jordond.filmstrip.effects.geometry.Crop
import dev.jordond.filmstrip.effects.geometry.KenBurns
import dev.jordond.filmstrip.effects.geometry.Rotate
import dev.jordond.filmstrip.effects.geometry.Scale
import dev.jordond.filmstrip.effects.overlay.ImageOverlay
import dev.jordond.filmstrip.effects.overlay.TextOverlay
import dev.jordond.filmstrip.export.ExportPath
import dev.jordond.filmstrip.export.ExportPlan
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.export.InertNotice
import dev.jordond.filmstrip.export.InertReason
import dev.jordond.filmstrip.export.Verdict
import dev.jordond.filmstrip.geometry.AspectRatio
import dev.jordond.filmstrip.geometry.Corner
import dev.jordond.filmstrip.geometry.Fill
import dev.jordond.filmstrip.geometry.Fit
import dev.jordond.filmstrip.geometry.NormalizedRect
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.ImageSource
import dev.jordond.filmstrip.motion.Easing
import dev.jordond.filmstrip.style.TextStyle
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlin.test.Test
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalFilmstripApi::class)
class InertPlanTest {
  private val fixture = PlannerFixture()

  @Test
  fun `a brightness of one is left out and named`() {
    val edit = single(fixture.clip(effects = listOf(Brightness(1f))))

    reasonsOf(edit) shouldContainExactly listOf(EffectIds.BRIGHTNESS.value to InertReason.NoChangeToFrame)
    clipEffectsOf(edit).shouldBeEmpty()
  }

  @Test
  fun `a brightness of a half is kept`() {
    val edit = single(fixture.clip(effects = listOf(Brightness(0.5f))))

    reasonsOf(edit).shouldBeEmpty()
    clipEffectsOf(edit).size shouldBe 1
  }

  @Test
  fun `a spec that declares itself inert is left out and named`() {
    val inert =
      object : EffectSpec {
        override val id = EffectId("test.inert")
        override val isInert = true
      }
    val edit = single(fixture.clip(effects = listOf(inert)))

    reasonsOf(edit) shouldContainExactly listOf("test.inert" to InertReason.NoChangeToFrame)
    clipEffectsOf(edit).shouldBeEmpty()
  }

  @Test
  fun `a vhs at zero intensity is left out and at a half is kept`() {
    val silent = single(fixture.clip(effects = listOf(Vhs(intensity = 0f))))
    val kept = single(fixture.clip(effects = listOf(Vhs(intensity = 0.5f))))

    reasonsOf(silent) shouldContainExactly listOf(Vhs.ID.value to InertReason.NoChangeToFrame)
    clipEffectsOf(silent).shouldBeEmpty()
    reasonsOf(kept).shouldBeEmpty()
    clipEffectsOf(kept).size shouldBe 1
  }

  @Test
  fun `a vhs is refused by name when the filters are not registered`() {
    val edit = single(fixture.clip(effects = listOf(Vhs(intensity = 0.5f))))

    val verdict = fixture.plan(edit, resolvers = listOf(BuiltInEffectResolver()))

    verdict
      .shouldBeInstanceOf<Verdict.Incapable>()
      .reasons
      .joinToString { it.toString() } shouldContain Vhs.ID.value
  }

  @Test
  fun `a clip brightness a track brightness undoes is left out with it`() {
    val edit =
      Composition(listOf(Track(listOf(fixture.clip(effects = listOf(Brightness(2f)))), effects = listOf(HALF))))

    reasonsOf(edit) shouldContainExactly
      listOf(
        EffectIds.BRIGHTNESS.value to InertReason.NoChangeToFrame,
        EffectIds.BRIGHTNESS.value to InertReason.NoChangeToFrame,
      )
    clipEffectsOf(edit).shouldBeEmpty()
  }

  @Test
  fun `a clip brightness a track brightness only partly undoes is kept`() {
    val edit =
      Composition(
        listOf(Track(listOf(fixture.clip(effects = listOf(Brightness(2f)))), effects = listOf(Brightness(0.75f)))),
      )

    reasonsOf(edit).shouldBeEmpty()
    clipEffectsOf(edit).size shouldBe 1
  }

  @Test
  fun `a track brightness that undoes only one clip is kept along with that clip's`() {
    val edit =
      Composition(
        listOf(Track(listOf(fixture.clip(effects = listOf(Brightness(2f))), fixture.clip()), effects = listOf(HALF))),
      )

    reasonsOf(edit).shouldBeEmpty()
  }

  @Test
  fun `a whole turn of hue and an identity matrix are left out`() {
    val edit = single(fixture.clip(effects = listOf(HueRotate(360f), ColorMatrix.Identity)))

    reasonsOf(edit).map { it.second } shouldContainExactly
      listOf(InertReason.NoChangeToFrame, InertReason.NoChangeToFrame)
    clipEffectsOf(edit).shouldBeEmpty()
  }

  @Test
  fun `a crop to the aspect the clip has is left out and one to four by three is kept`() {
    val same = single(fixture.clip(effects = listOf(Crop(AspectRatio(16, 9)))))
    val narrower = single(fixture.clip(effects = listOf(Crop(AspectRatio(4, 3)))))

    reasonsOf(same) shouldContainExactly listOf(EffectIds.CROP.value to InertReason.NoChangeToFrame)
    clipEffectsOf(same).shouldBeEmpty()
    reasonsOf(narrower).shouldBeEmpty()
  }

  @Test
  fun `a pan from the whole frame to the whole frame is left out and named for every easing`() {
    Easing.entries.forEach { easing ->
      val edit = single(fixture.clip(effects = listOf(KenBurns(NormalizedRect.Full, NormalizedRect.Full, easing))))

      reasonsOf(edit) shouldContainExactly listOf(EffectIds.KEN_BURNS.value to InertReason.NoChangeToFrame)
      clipEffectsOf(edit).shouldBeEmpty()
    }
  }

  @Test
  fun `a pan that holds one region of the frame is kept`() {
    val edit = single(fixture.clip(effects = listOf(KenBurns(REGION, REGION))))

    reasonsOf(edit).shouldBeEmpty()
    clipEffectsOf(edit).size shouldBe 1
  }

  @Test
  fun `a pan that starts on the whole frame and ends on a region is kept`() {
    val edit = single(fixture.clip(effects = listOf(KenBurns(NormalizedRect.Full, REGION))))

    reasonsOf(edit).shouldBeEmpty()
    clipEffectsOf(edit).size shouldBe 1
  }

  @Test
  fun `a whole frame pan beside a crop drops only the pan`() {
    val crop = Crop(AspectRatio(4, 3))
    val both = single(fixture.clip(effects = listOf(crop, KenBurns(NormalizedRect.Full, NormalizedRect.Full))))
    val alone = single(fixture.clip(effects = listOf(crop)))

    reasonsOf(both) shouldContainExactly listOf(EffectIds.KEN_BURNS.value to InertReason.NoChangeToFrame)
    clipEffectsOf(both).map { it.specId } shouldBe clipEffectsOf(alone).map { it.specId }
    val withPan =
      fixture
        .resolve(both)
        .tracks
        .single()
        .clips
        .single()
        .placement
    val without =
      fixture
        .resolve(alone)
        .tracks
        .single()
        .clips
        .single()
        .placement
    withPan.drawnSize shouldBe without.drawnSize
    withPan.drawnRect shouldBe without.drawnRect
    withPan.canvasInFrame shouldBe without.canvasInFrame
    withPan.fit shouldBe without.fit
  }

  @Test
  fun `a whole turn is left out and a quarter turn is kept`() {
    reasonsOf(single(fixture.clip(effects = listOf(Rotate(360))))) shouldContainExactly
      listOf(EffectIds.ROTATE.value to InertReason.NoChangeToFrame)
    reasonsOf(single(fixture.clip(effects = listOf(Rotate(90))))).shouldBeEmpty()
  }

  @Test
  fun `an overlay at zero opacity is never visible and one at a half is kept`() {
    val hidden = single(fixture.clip(effects = listOf(overlay(opacity = 0f))))
    val half = single(fixture.clip(effects = listOf(overlay(opacity = 0.5f))))

    reasonsOf(hidden) shouldContainExactly listOf(EffectIds.IMAGE_OVERLAY.value to InertReason.NeverVisible)
    clipEffectsOf(hidden).shouldBeEmpty()
    reasonsOf(half).shouldBeEmpty()
  }

  @Test
  fun `an overlay whose window falls after the clip is never visible`() {
    val after = single(fixture.clip(effects = listOf(overlay(window = TimeRange.of(7.seconds, 8.seconds)))))
    val halfInside = single(fixture.clip(effects = listOf(overlay(window = TimeRange.of(5.seconds, 8.seconds)))))

    reasonsOf(after).map { it.second } shouldContainExactly listOf(InertReason.NeverVisible)
    reasonsOf(halfInside).shouldBeEmpty()
  }

  @Test
  fun `a layer at opacity zero is listed once and stays laid with its sound`() {
    val layer = fixture.clip(audioRate = 48_000)
    val placement = LayerPlacement(NormalizedRect(0.5f, 0.5f, 1f, 1f), opacity = 0f)
    val edit = Composition(listOf(Track(listOf(fixture.clip())), Track(listOf(layer), placement = placement)))

    val plan = fixture.plan(edit).shouldBeInstanceOf<Verdict.Capable>().plan
    val notice = plan.inertNotices.single()
    notice.subjectAndReason() shouldBe ("placement" to InertReason.NeverVisible)
    notice.message shouldContain "track 1"
    val laid =
      fixture
        .resolve(edit)
        .tracks[1]
        .clips
        .single()
    laid.source shouldBe layer.source
    (laid.audioTrack != null) shouldBe true
  }

  @Test
  fun `empty text is never visible and never reaches a backend`() {
    val edit = single(fixture.clip(effects = listOf(TextOverlay(""))))

    val plan = fixture.plan(edit, resolvers = REFUSES_TEXT).shouldBeInstanceOf<Verdict.Capable>().plan
    plan.inertNotices.map(InertNotice::subjectAndReason) shouldContainExactly
      listOf(EffectIds.TEXT_OVERLAY.value to InertReason.NeverVisible)
  }

  @Test
  fun `empty text whose window falls after the clip gets one notice`() {
    val late = TextOverlay("", visibleDuring = TimeRange.of(7.seconds, 8.seconds))
    val edit = single(fixture.clip(effects = listOf(late)))

    val plan = fixture.plan(edit, resolvers = REFUSES_TEXT).shouldBeInstanceOf<Verdict.Capable>().plan
    plan.inertNotices.map(InertNotice::subjectAndReason) shouldContainExactly
      listOf(EffectIds.TEXT_OVERLAY.value to InertReason.NeverVisible)
  }

  @Test
  fun `a letter is kept and so is a space over a plate`() {
    val letter = single(fixture.clip(effects = listOf(TextOverlay("a"))))
    val plated = single(fixture.clip(effects = listOf(TextOverlay(" ", TextStyle(backgroundColor = PLATE)))))

    reasonsOf(letter).shouldBeEmpty()
    reasonsOf(plated).shouldBeEmpty()
    fixture.plan(plated, resolvers = REFUSES_TEXT).shouldBeInstanceOf<Verdict.Incapable>()
  }

  @Test
  fun `a track overlay drawn over the second clip only is kept`() {
    val window = overlay(window = TimeRange.of(7.seconds, 8.seconds))
    val edit = Composition(listOf(Track(listOf(fixture.clip(), fixture.clip()), effects = listOf(window))))

    reasonsOf(edit).shouldBeEmpty()
  }

  @Test
  fun `a fill no clip leaves bars for is left out`() {
    val edit = Composition(listOf(Track(listOf(fixture.clip(), fixture.clip(size = Size(1280, 720))))), fill = BLUR)

    reasonsOf(edit) shouldContainExactly listOf("fill" to InertReason.NoChangeToFrame)
    fixture.resolve(edit).fill shouldBe Fill.Black
  }

  @Test
  fun `a fill behind a clip with alpha is kept even when the clip covers the frame`() {
    val edit = Composition(listOf(Track(listOf(fixture.clip(hasAlpha = true)))), fill = BLUR)

    fixture.resolve(edit).fill shouldBe BLUR
  }

  @Test
  fun `a fill behind a four by three clip is kept`() {
    val edit =
      Composition(listOf(Track(listOf(fixture.clip(), fixture.clip(size = Size(1440, 1080))))), fill = BLUR)

    reasonsOf(edit).shouldBeEmpty()
    fixture.resolve(edit).fill shouldBe BLUR
  }

  @Test
  fun `a fill behind a clip whose own scale crops is left out`() {
    val cropped = fixture.clip(size = Size(1440, 1080), effects = listOf(Scale(1080, Fit.Crop)))
    val edit = Composition(listOf(Track(listOf(fixture.clip(), cropped))), fill = BLUR)

    reasonsOf(edit) shouldContainExactly listOf("fill" to InertReason.NoChangeToFrame)
    fixture.resolve(edit).fill shouldBe Fill.Black
  }

  @Test
  fun `a fill inside the canvas of a letterboxing crop is kept`() {
    val boxed = fixture.clip(effects = listOf(Crop(AspectRatio(1, 1), Fit.Contain)))
    val edit = Composition(listOf(Track(listOf(boxed))), fill = BLUR)

    reasonsOf(edit).shouldBeEmpty()
    fixture.resolve(edit).fill shouldBe BLUR
  }

  @Test
  fun `a fill behind a two pixel bar is kept at every height the edit is lowered at`() {
    val edit =
      Composition(listOf(Track(listOf(fixture.clip(), fixture.clip(size = Size(1918, 1080))))), fill = BLUR)

    noticesAtEveryHeight(edit).forEach { it.shouldBeEmpty() }
  }

  @Test
  fun `a fill behind a bar under a pixel of the natural frame is left out at every height`() {
    val edit =
      Composition(listOf(Track(listOf(fixture.clip(), fixture.clip(size = Size(19200, 10805))))), fill = BLUR)

    noticesAtEveryHeight(edit).forEach { it shouldContainExactly listOf("fill" to InertReason.NoChangeToFrame) }
  }

  @Test
  fun `a fill behind a late track is kept`() {
    val edit =
      Composition(
        listOf(
          Track(listOf(fixture.clip()), start = 1.seconds),
          Track(listOf(fixture.audioOnlyClip()), TrackContent.Audio),
        ),
        fill = BLUR,
      )

    reasonsOf(edit).shouldBeEmpty()
  }

  @Test
  fun `a fade with the audio removed has no stream to apply to`() {
    val clip = fixture.clip(audioRate = 48_000, fadeIn = 1.seconds)
    val edit = Composition(listOf(Track(listOf(clip))), audio = AudioSpec.Remove)

    reasonsOf(edit) shouldContainExactly listOf("fadeIn" to InertReason.NoStreamToApplyTo)
  }

  @Test
  fun `a fade on a clip with no audio has no stream to apply to`() {
    reasonsOf(single(fixture.clip(fadeOut = 1.seconds))) shouldContainExactly
      listOf("fadeOut" to InertReason.NoStreamToApplyTo)
  }

  @Test
  fun `a fade over kept audio is kept`() {
    reasonsOf(single(fixture.clip(audioRate = 48_000, fadeIn = 1.seconds))).shouldBeEmpty()
  }

  @Test
  fun `a clip whose only effects are inert copies`() {
    val edit = single(fixture.clip(audioRate = 48_000, effects = listOf(Brightness(1f), Crop(AspectRatio(16, 9)))))

    val plan = fixture.plan(edit).shouldBeInstanceOf<Verdict.Capable>().plan
    plan.path shouldBe ExportPath.Copy
    plan.copyBlockedBy.shouldBeEmpty()
    plan.inertNotices.size shouldBe 2
  }

  @Test
  fun `a strict export of a clip whose only effects are inert copies`() {
    val edit = single(fixture.clip(audioRate = 48_000, effects = listOf(Brightness(1f))))

    val plan = fixture.plan(edit, ExportSpec(strict = true)).shouldBeInstanceOf<Verdict.Capable>().plan
    plan.path shouldBe ExportPath.Copy
    plan.copyBlockedBy.shouldBeEmpty()
  }

  @Test
  fun `the plan carries the edit as it was written`() {
    val edit = single(fixture.clip(effects = listOf(Rotate(360), Brightness(0.5f))))

    val plan = planOf(edit)
    plan.composition shouldBe edit
    plan.effectOrder.map { it.spec } shouldBe listOf<EffectSpec>(Brightness(0.5f))
  }

  @Test
  fun `a speed on a still is left out and named`() {
    val edit = single(fixture.imageClip(duration = 5.seconds).withSpeed(1.5))

    reasonsOf(edit) shouldContainExactly listOf("speed" to InertReason.NoChangeToFrame)
    fixture
      .resolve(edit)
      .tracks
      .first()
      .clips
      .single()
      .speed.constantFactor shouldBe 1.0
  }

  @Test
  fun `taking an inert effect off a clip keeps its speed`() {
    val edit = single(fixture.clip(effects = listOf(Brightness(1f))).withSpeed(0.7))

    reasonsOf(edit) shouldContainExactly listOf(EffectIds.BRIGHTNESS.value to InertReason.NoChangeToFrame)
    fixture
      .resolve(edit)
      .tracks
      .first()
      .clips
      .single()
      .speed.constantFactor shouldBe 0.7
  }

  @Test
  fun `a speed on a video clip is not inert`() {
    reasonsOf(single(fixture.clip().withSpeed(0.7))).shouldBeEmpty()
  }

  @Test
  fun `a transition in on a silent audio track clip is left out and named`() {
    val edit = withAudioTrack(fixture.clip().withTransitionIn(DISSOLVE))

    reasonsOf(edit) shouldContainExactly listOf("transitionIn" to InertReason.NoStreamToApplyTo)
    fixture
      .resolve(edit)
      .tracks[1]
      .clips
      .single()
      .transitionIn
      .shouldBeNull()
  }

  @Test
  fun `a transition out on a silent audio track clip is left out and named`() {
    val edit = withAudioTrack(fixture.clip().withTransitionOut(DISSOLVE))

    reasonsOf(edit) shouldContainExactly listOf("transitionOut" to InertReason.NoStreamToApplyTo)
  }

  @Test
  fun `a transition on a clip that sounds is kept on an audio track`() {
    withAudioTrack(fixture.clip(audioRate = AUDIO_RATE).withTransitionIn(DISSOLVE)).let {
      reasonsOf(it).shouldBeEmpty()
    }
    withAudioTrack(fixture.clip(audioRate = AUDIO_RATE).withTransitionOut(DISSOLVE)).let {
      reasonsOf(it).shouldBeEmpty()
    }
  }

  @Test
  fun `a transition that draws the picture is kept on a clip that is silent`() {
    reasonsOf(single(fixture.clip().withTransitionIn(DISSOLVE))).shouldBeEmpty()
    reasonsOf(single(fixture.clip().withTransitionOut(DISSOLVE))).shouldBeEmpty()
  }

  @Test
  fun `a fade through with a cut on an audio track draws and ramps nothing`() {
    val cut = Transition(TransitionKind.FadeThrough(), 1.seconds, audio = AudioCrossfade.Cut)
    val edit =
      withAudioTrack(fixture.clip(audioRate = AUDIO_RATE), fixture.clip(audioRate = AUDIO_RATE).withTransitionIn(cut))

    reasonsOf(edit) shouldContainExactly listOf("transitionIn" to InertReason.NoStreamToApplyTo)
  }

  @Test
  fun `a fade through on an audio track is kept when either side sounds`() {
    val fade = Transition(TransitionKind.FadeThrough(), 1.seconds)

    reasonsOf(withAudioTrack(fixture.clip(audioRate = AUDIO_RATE), fixture.clip().withTransitionIn(fade)))
      .shouldBeEmpty()
    reasonsOf(withAudioTrack(fixture.clip(), fixture.clip(audioRate = AUDIO_RATE).withTransitionIn(fade)))
      .shouldBeEmpty()
    reasonsOf(withAudioTrack(fixture.clip(), fixture.clip().withTransitionIn(fade))) shouldContainExactly
      listOf("transitionIn" to InertReason.NoStreamToApplyTo)
  }

  @Test
  fun `a dissolve that moves a clip on a silent audio track is kept`() {
    reasonsOf(withAudioTrack(fixture.clip(), fixture.clip().withTransitionIn(DISSOLVE))).shouldBeEmpty()
  }

  @Test
  fun `a fill a first clip dissolves from is kept`() {
    val edit = Composition(listOf(Track(listOf(fixture.clip().withTransitionIn(DISSOLVE)))), fill = Fill.White)

    reasonsOf(edit).shouldBeEmpty()
    fixture.resolve(edit).fill shouldBe Fill.White
  }

  @Test
  fun `a fill a last clip dissolves out to is kept`() {
    val edit = Composition(listOf(Track(listOf(fixture.clip().withTransitionOut(DISSOLVE)))), fill = Fill.White)

    reasonsOf(edit).shouldBeEmpty()
    fixture.resolve(edit).fill shouldBe Fill.White
  }

  @Test
  fun `a fill a fade through never shows is still left out`() {
    val fade = Transition(TransitionKind.FadeThrough(), 1.seconds)
    val edit = Composition(listOf(Track(listOf(fixture.clip().withTransitionIn(fade)))), fill = Fill.White)

    reasonsOf(edit) shouldContainExactly listOf("fill" to InertReason.NoChangeToFrame)
    fixture.resolve(edit).fill shouldBe Fill.Black
  }

  @Test
  fun `a fill is left out when the dissolve that would show it is left out`() {
    val edit =
      Composition(
        listOf(
          Track(listOf(fixture.clip())),
          Track(listOf(fixture.clip().withTransitionIn(DISSOLVE)), TrackContent.Audio),
        ),
        fill = Fill.White,
      )

    reasonsOf(edit) shouldContainExactly
      listOf("transitionIn" to InertReason.NoStreamToApplyTo, "fill" to InertReason.NoChangeToFrame)
  }

  @Test
  fun `an overlay reads the span of a clip a dissolve opened early`() {
    val outside = TimeRange.of(11.seconds, 12.seconds)
    val second = fixture.clip(effects = listOf(overlay(window = outside))).withTransitionIn(DISSOLVE)
    val edit = Composition(listOf(Track(listOf(fixture.clip(), second))))

    reasonsOf(edit) shouldContainExactly listOf(EffectIds.IMAGE_OVERLAY.value to InertReason.NeverVisible)
  }

  private fun withAudioTrack(vararg clips: Clip): Composition =
    Composition(listOf(Track(listOf(fixture.clip())), Track(clips.toList(), TrackContent.Audio)))

  private fun single(clip: Clip): Composition = Composition(listOf(Track(listOf(clip))))

  private fun planOf(edit: Composition): ExportPlan = fixture.plan(edit).shouldBeInstanceOf<Verdict.Capable>().plan

  private fun reasonsOf(edit: Composition): List<Pair<String, InertReason>> =
    planOf(edit).inertNotices.map(InertNotice::subjectAndReason)

  private fun noticesAtEveryHeight(edit: Composition): List<List<Pair<String, InertReason>>> =
    listOf(
      fixture.plan(edit),
      fixture.plan(edit, ExportSpec(heightPx = 270)),
      fixture.plan(edit, ExportSpec(heightPx = 2160)),
      fixture.plan(edit, ExportSpec(heightPx = 270), layoutSize = Size(1920, 1080)),
    ).map { verdict ->
      verdict
        .shouldBeInstanceOf<Verdict.Capable>()
        .plan.inertNotices
        .map(InertNotice::subjectAndReason)
    }

  private fun clipEffectsOf(edit: Composition) =
    fixture
      .resolve(edit)
      .tracks
      .first()
      .clips
      .first()
      .effects

  private fun overlay(
    opacity: Float = 1f,
    window: TimeRange? = null,
  ): ImageOverlay =
    ImageOverlay(ImageSource.ofPath("/logo.png"), Corner.TopStart, opacity = opacity, visibleDuring = window)

  private companion object {
    val BLUR = Fill.Blurred(radius = 0.1f)
    val HALF = Brightness(0.5f)
    val REGION = NormalizedRect(0.1f, 0.1f, 0.6f, 0.7f)
    val PLATE = ArgbColor(0xFF000000)
    val DISSOLVE = Transition(TransitionKind.Dissolve, 1.seconds)
    const val AUDIO_RATE = 48_000
    val REFUSES_TEXT = listOf(FakeResolver(refuse = setOf(EffectIds.TEXT_OVERLAY)))
  }
}

private fun InertNotice.subjectAndReason(): Pair<String, InertReason> = subject to reason
