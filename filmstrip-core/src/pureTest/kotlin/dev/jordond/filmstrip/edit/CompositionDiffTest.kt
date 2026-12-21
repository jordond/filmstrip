package dev.jordond.filmstrip.edit

import dev.jordond.filmstrip.ExperimentalFilmstripApi
import dev.jordond.filmstrip.color.ArgbColor
import dev.jordond.filmstrip.effect.EffectId
import dev.jordond.filmstrip.effect.EffectIds
import dev.jordond.filmstrip.effect.EffectSpec
import dev.jordond.filmstrip.effect.EffectStage
import dev.jordond.filmstrip.geometry.Fill
import dev.jordond.filmstrip.geometry.NormalizedRect
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.AudioTrackId
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.motion.Easing
import io.kotest.matchers.shouldBe
import kotlin.test.Test
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalFilmstripApi::class)
class CompositionDiffTest {
  @Test
  fun `a null previous is structural`() {
    diff(previous = null, next = composition(clip())) shouldBe CompositionDiff.Structural
  }

  @Test
  fun `an untouched composition is equal`() {
    val edit = composition(clip(effects = listOf(fakeEffect(EffectIds.ROTATE, EffectStage.Geometry))))

    diff(edit, edit) shouldBe CompositionDiff.Equal
  }

  @Test
  fun `rebuilding the same edit through a copy method still reports equal`() {
    val crop = fakeEffect(EffectIds.CROP_RECT, EffectStage.Geometry, rect = 0.8f)
    val original = composition(clip(effects = listOf(crop)))
    val rebuilt = original.withEffects(original.effects)

    diff(original, rebuilt) shouldBe CompositionDiff.Equal
  }

  @Test
  fun `adding a clip is structural`() {
    val previous = composition(clip())
    val next = composition(clip(), clip(path = "/fixtures/second.mp4"))

    diff(previous, next) shouldBe CompositionDiff.Structural
  }

  @Test
  fun `reordering clips is structural`() {
    val a = clip(path = "/fixtures/a.mp4")
    val b = clip(path = "/fixtures/b.mp4")

    diff(composition(a, b), composition(b, a)) shouldBe CompositionDiff.Structural
  }

  @Test
  fun `changing a clip's source is structural`() {
    val previous = composition(clip(path = "/fixtures/a.mp4"))
    val next = composition(clip(path = "/fixtures/b.mp4"))

    diff(previous, next) shouldBe CompositionDiff.Structural
  }

  @Test
  fun `changing a clip's trim is structural`() {
    val previous = composition(clip(trim = TimeRange(0.seconds, 2.seconds)))
    val next = composition(clip(trim = TimeRange(0.seconds, 3.seconds)))

    diff(previous, next) shouldBe CompositionDiff.Structural
  }

  @Test
  fun `changing a clip's speed is structural`() {
    val trim = TimeRange(0.seconds, 2.seconds)

    diff(composition(clip(trim = trim)), composition(clip(trim = trim).withSpeed(1.5))) shouldBe
      CompositionDiff.Structural
  }

  @Test
  fun `changing only a clip's audio track is structural`() {
    val previous = composition(clip().withAudioTrack(AudioTrackId(2)))
    val next = composition(clip().withAudioTrack(AudioTrackId(3)))

    diff(previous, next) shouldBe CompositionDiff.Structural
    diff(composition(clip()), next) shouldBe CompositionDiff.Structural
  }

  @Test
  fun `any change to either transition is structural and moves the revision`() {
    val base = Transition(TransitionKind.FadeThrough(ArgbColor.White), 1.seconds)
    val changed =
      listOf(
        base.withEasing(Easing.EaseIn),
        base.withKind(TransitionKind.FadeThrough(ArgbColor.Black)),
        base.withDuration(2.seconds),
        base.withAudio(AudioCrossfade.Cut),
      )
    val withers: List<(Clip, Transition?) -> Clip> =
      listOf({ c, t -> c.withTransitionIn(t) }, { c, t -> c.withTransitionOut(t) })

    withers.forEach { set ->
      val previous = composition(set(clip(), base))
      changed.forEach { next ->
        diff(previous, composition(set(clip(), next))) shouldBe CompositionDiff.Structural
        (previous.effectsRevision() == composition(set(clip(), next)).effectsRevision()) shouldBe false
      }
      diff(previous, composition(set(clip(), null))) shouldBe CompositionDiff.Structural
      diff(composition(clip()), previous) shouldBe CompositionDiff.Structural
      (composition(clip()).effectsRevision() == previous.effectsRevision()) shouldBe false
      diff(previous, composition(set(clip(), base))) shouldBe CompositionDiff.Equal
    }
  }

  @Test
  fun `a dissolve kind change is structural`() {
    val dissolve = Transition(TransitionKind.Dissolve, 1.seconds)
    val fade = dissolve.withKind(TransitionKind.FadeThrough())

    diff(composition(clip().withTransitionIn(dissolve)), composition(clip().withTransitionIn(fade))) shouldBe
      CompositionDiff.Structural
  }

  @Test
  fun `changing a track's start is structural`() {
    val previous = Composition(listOf(Track(listOf(clip()), start = 0.seconds)))
    val next = Composition(listOf(Track(listOf(clip()), start = 1.seconds)))

    diff(previous, next) shouldBe CompositionDiff.Structural
  }

  @Test
  fun `changing a track's looping is structural`() {
    val previous = Composition(listOf(Track(listOf(clip()), looping = false)))
    val next = Composition(listOf(Track(listOf(clip()), looping = true)))

    diff(previous, next) shouldBe CompositionDiff.Structural
  }

  @Test
  fun `changing a track's content is structural`() {
    val previous = Composition(listOf(Track(listOf(clip()), content = TrackContent.AudioAndVideo)))
    val next = Composition(listOf(Track(listOf(clip()), content = TrackContent.Video)))

    diff(previous, next) shouldBe CompositionDiff.Structural
  }

  @Test
  fun `moving a layer or changing its opacity is parameters only and moves the revision`() {
    val placed = LayerPlacement(NormalizedRect(0.1f, 0.1f, 0.5f, 0.5f), opacity = 0.5f)
    val previous = layered(placed)

    listOf(placed.withRect(NormalizedRect(0.2f, 0.1f, 0.6f, 0.5f)), placed.withOpacity(0.8f), null).forEach {
      val next = layered(it)
      diff(previous, next) shouldBe CompositionDiff.ParametersOnly
      (previous.effectsRevision() == next.effectsRevision()) shouldBe false
    }
  }

  @Test
  fun `changing a placed layer's content is structural`() {
    val placed = LayerPlacement(NormalizedRect(0.1f, 0.1f, 0.5f, 0.5f))
    val previous = layered(placed)
    val next = previous.withTracks(listOf(previous.tracks[0], previous.tracks[1].withContent(TrackContent.Video)))

    diff(previous, next) shouldBe CompositionDiff.Structural
  }

  @Test
  fun `committing a crop is parameters only rather than structural`() {
    val previous = composition(clip(effects = listOf(fakeEffect(EffectIds.CROP_RECT, EffectStage.Geometry, rect = 1f))))
    val next = composition(clip(effects = listOf(fakeEffect(EffectIds.CROP_RECT, EffectStage.Geometry, rect = 0.8f))))

    diff(previous, next) shouldBe CompositionDiff.ParametersOnly
  }

  @Test
  fun `changing the fill is parameters only`() {
    val previous = composition(clip(), fill = Fill.Black)
    val next = composition(clip(), fill = Fill.White)

    diff(previous, next) shouldBe CompositionDiff.ParametersOnly
  }

  @Test
  fun `changing the output frame is parameters only and moves the revision`() {
    val previous = composition(clip())
    val next = previous.withFrame(OutputFrame.Fixed(Size(640, 480)))

    diff(previous, next) shouldBe CompositionDiff.ParametersOnly
    (previous.effectsRevision() == next.effectsRevision()) shouldBe false
  }

  @Test
  fun `the same output frame twice is equal`() {
    val previous = composition(clip()).withFrame(OutputFrame.Fixed(Size(640, 480)))
    val next = previous.withFill(Fill.Black).withFrame(OutputFrame.Fixed(Size(640, 480)))

    diff(previous, next) shouldBe CompositionDiff.Equal
    next.effectsRevision() shouldBe previous.effectsRevision()
  }

  @Test
  fun `changing the audio mix alone is parameters only`() {
    val previous = composition(clip(), audio = AudioSpec.Keep)
    val next = composition(clip(), audio = AudioSpec.Mute)

    diff(previous, next) shouldBe CompositionDiff.ParametersOnly
  }

  @Test
  fun `reordering effects that resolve to the same pipeline is equal`() {
    val rotate = fakeEffect(EffectIds.ROTATE, EffectStage.Geometry)
    val flip = fakeEffect(EffectIds.FLIP, EffectStage.Geometry)
    val previous = composition(clip(effects = listOf(rotate, flip)))
    val next = composition(clip(effects = listOf(flip, rotate)))

    diff(previous, next) shouldBe CompositionDiff.Equal
  }

  @Test
  fun `reordering same-ranked effects changes the pipeline`() {
    val crop = fakeEffect(EffectIds.CROP, EffectStage.Geometry)
    val cropRect = fakeEffect(EffectIds.CROP_RECT, EffectStage.Geometry)
    val previous = composition(clip(effects = listOf(crop, cropRect)))
    val next = composition(clip(effects = listOf(cropRect, crop)))

    diff(previous, next) shouldBe CompositionDiff.ParametersOnly
  }

  @Test
  fun `a crop commit changes the revision even though it is a parameter change`() {
    val previous = composition(clip(effects = listOf(fakeEffect(EffectIds.CROP_RECT, EffectStage.Geometry, rect = 1f))))
    val next = composition(clip(effects = listOf(fakeEffect(EffectIds.CROP_RECT, EffectStage.Geometry, rect = 0.8f))))

    diff(previous, next) shouldBe CompositionDiff.ParametersOnly
    (previous.effectsRevision() == next.effectsRevision()) shouldBe false
  }

  @Test
  fun `nothing that would change a rendered frame holds the revision`() {
    val effects = listOf(fakeEffect(EffectIds.ROTATE, EffectStage.Geometry))
    val previous = composition(clip(effects = effects), audio = AudioSpec.Keep)
    val next = composition(clip(effects = effects), audio = AudioSpec.Mute)

    previous.effectsRevision() shouldBe next.effectsRevision()
  }

  @Test
  fun `a clip's own audio level never reaches the revision`() {
    val previous = composition(clip(audio = AudioLevel.Mute))
    val next = composition(clip(audio = AudioLevel.Volume(0.4f)))

    previous.effectsRevision() shouldBe next.effectsRevision()
  }

  @Test
  fun `a clip's audio track never reaches the revision`() {
    val previous = composition(clip().withAudioTrack(AudioTrackId(2)))
    val next = composition(clip().withAudioTrack(AudioTrackId(3)))

    previous.effectsRevision() shouldBe next.effectsRevision()
  }

  @Test
  fun `a freshly rebuilt composition with the same edit hashes the same`() {
    val crop = fakeEffect(EffectIds.CROP_RECT, EffectStage.Geometry, rect = 0.8f)
    val original = composition(clip(effects = listOf(crop)))
    val rebuilt = original.withEffects(original.effects)

    original.effectsRevision() shouldBe rebuilt.effectsRevision()
  }

  @Test
  fun `reordering effects that resolve to the same pipeline holds the revision`() {
    val rotate = fakeEffect(EffectIds.ROTATE, EffectStage.Geometry)
    val flip = fakeEffect(EffectIds.FLIP, EffectStage.Geometry)
    val previous = composition(clip(effects = listOf(rotate, flip)))
    val next = composition(clip(effects = listOf(flip, rotate)))

    previous.effectsRevision() shouldBe next.effectsRevision()
  }

  @Test
  fun `reordering same-ranked effects changes the revision`() {
    val crop = fakeEffect(EffectIds.CROP, EffectStage.Geometry)
    val cropRect = fakeEffect(EffectIds.CROP_RECT, EffectStage.Geometry)
    val previous = composition(clip(effects = listOf(crop, cropRect)))
    val next = composition(clip(effects = listOf(cropRect, crop)))

    (previous.effectsRevision() == next.effectsRevision()) shouldBe false
  }

  @Test
  fun `changing the fill changes the revision`() {
    val previous = composition(clip(), fill = Fill.Black)
    val next = composition(clip(), fill = Fill.White)

    (previous.effectsRevision() == next.effectsRevision()) shouldBe false
  }

  @Test
  fun `a structural change also changes the revision`() {
    val previous = composition(clip(trim = TimeRange(0.seconds, 2.seconds)))
    val next = composition(clip(trim = TimeRange(0.seconds, 3.seconds)))

    (previous.effectsRevision() == next.effectsRevision()) shouldBe false
  }

  private fun composition(
    vararg clips: Clip,
    fill: Fill = Fill.Black,
    audio: AudioSpec = AudioSpec.Keep,
  ): Composition = Composition(listOf(Track(clips.toList())), audio = audio, fill = fill)

  private fun layered(placement: LayerPlacement?): Composition =
    Composition(listOf(Track(listOf(clip())), Track(listOf(clip("/fixtures/layer.mp4")), placement = placement)))

  private fun clip(
    path: String = "/fixtures/clip.mp4",
    trim: TimeRange? = null,
    effects: List<EffectSpec> = emptyList(),
    audio: AudioLevel = AudioLevel.Inherit,
  ): Clip = Clip(MediaSource.ofPath(path), trim, effects, audio)

  private fun fakeEffect(
    specId: EffectId,
    specStage: EffectStage,
    rect: Float = 0f,
  ): EffectSpec = FakeEffect(specId, specStage, rect)

  private data class FakeEffect(
    override val id: EffectId,
    override val stage: EffectStage,
    val rect: Float,
  ) : EffectSpec
}
