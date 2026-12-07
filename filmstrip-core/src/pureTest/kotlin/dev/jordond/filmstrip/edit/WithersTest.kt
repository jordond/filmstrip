package dev.jordond.filmstrip.edit

import dev.jordond.filmstrip.color.ArgbColor
import dev.jordond.filmstrip.geometry.Fill
import dev.jordond.filmstrip.geometry.NormalizedRect
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.motion.Easing
import io.kotest.matchers.shouldBe
import kotlin.test.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class WithersTest {
  private val clip =
    Clip(
      source = MediaSource.ofPath("/fixtures/clip.mp4"),
      trim = TimeRange.of(1.seconds, 3.seconds),
      audio = AudioLevel.Volume(0.5f),
      snapWithin = 200.milliseconds,
      fadeIn = 100.milliseconds,
      fadeOut = 300.milliseconds,
      speed = ClipSpeed.Constant(0.7),
    )

  private val track =
    Track(
      clips = listOf(clip),
      content = TrackContent.Audio,
      audio = AudioLevel.Volume(0.25f),
      start = 2.seconds,
      looping = true,
      fadeIn = 400.milliseconds,
      fadeOut = 500.milliseconds,
    )

  @Test
  fun eachClipWitherChangesOnlyItsOwnProperty() {
    clip.withFadeIn(1.seconds) shouldBe
      Clip(clip.source, clip.trim, clip.effects, clip.audio, clip.snapWithin, 1.seconds, clip.fadeOut, clip.speed)
    clip.withFadeOut(1.seconds) shouldBe
      Clip(clip.source, clip.trim, clip.effects, clip.audio, clip.snapWithin, clip.fadeIn, 1.seconds, clip.speed)
    clip.withSpeed(1.5) shouldBe
      Clip(
        clip.source,
        clip.trim,
        clip.effects,
        clip.audio,
        clip.snapWithin,
        clip.fadeIn,
        clip.fadeOut,
        ClipSpeed.Constant(1.5),
      )
    clip.withTrim(null).speed shouldBe clip.speed
    clip.withEffects(emptyList()).speed shouldBe clip.speed
    clip.withAudio(AudioLevel.Mute).speed shouldBe clip.speed
    clip.withSnapWithin(Duration.ZERO).speed shouldBe clip.speed
  }

  @Test
  fun theTransitionWithersChangeOnlyTheirOwnProperty() {
    val into = Transition(TransitionKind.FadeThrough(ArgbColor.White), 1.seconds)
    val out = Transition(TransitionKind.FadeThrough(), 2.seconds, Easing.Linear, AudioCrossfade.Cut)
    val both = clip.withTransitionIn(into).withTransitionOut(out)

    both.transitionIn shouldBe into
    both.transitionOut shouldBe out
    both.withTransitionIn(null) shouldBe clip.withTransitionOut(out)
    both.withTransitionOut(null) shouldBe clip.withTransitionIn(into)
    both.withSpeed(2.0).transitionOut shouldBe out
    both.withFadeIn(1.seconds).transitionIn shouldBe into
    clip.transitionIn shouldBe null
    clip.transitionOut shouldBe null
  }

  @Test
  fun eachTrackWitherChangesOnlyItsOwnProperty() {
    fun copy(
      content: TrackContent = track.content,
      start: Duration = track.start,
      looping: Boolean = track.looping,
      fadeIn: Duration = track.fadeIn,
      fadeOut: Duration = track.fadeOut,
      placement: LayerPlacement? = track.placement,
    ) = Track(track.clips, content, track.effects, track.audio, start, looping, fadeIn, fadeOut, placement = placement)

    track.withContent(TrackContent.AudioAndVideo) shouldBe copy(content = TrackContent.AudioAndVideo)
    track.withStart(5.seconds) shouldBe copy(start = 5.seconds)
    track.withLooping(false) shouldBe copy(looping = false)
    track.withFadeIn(1.seconds) shouldBe copy(fadeIn = 1.seconds)
    track.withFadeOut(1.seconds) shouldBe copy(fadeOut = 1.seconds)
    val placement = LayerPlacement(NormalizedRect(0.25f, 0.25f, 0.75f, 0.75f), opacity = 0.4f)
    track.withPlacement(placement) shouldBe copy(placement = placement)
    track.withPlacement(placement).withPlacement(null) shouldBe track
  }

  @Test
  fun everyCompositionWitherKeepsTheOutputFrame() {
    val frame = OutputFrame.Fixed(Size(640, 480))
    val edit = Composition(listOf(track)).withFrame(frame)

    edit.frame shouldBe frame
    edit.withClips(listOf(clip)).frame shouldBe frame
    edit.withTracks(edit.tracks).frame shouldBe frame
    edit.withEffects(emptyList()).frame shouldBe frame
    edit.withAudio(AudioSpec.Mute).frame shouldBe frame
    edit.withFill(Fill.White).frame shouldBe frame
    edit.withAudioEffects(emptyList()).frame shouldBe frame
    compositionOf { track(track).frame(frame) }.frame shouldBe frame
  }
}
