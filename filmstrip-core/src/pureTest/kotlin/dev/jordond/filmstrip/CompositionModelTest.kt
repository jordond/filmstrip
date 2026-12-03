package dev.jordond.filmstrip

import dev.jordond.filmstrip.audio.AudioEffectSpec
import dev.jordond.filmstrip.edit.AudioLevel
import dev.jordond.filmstrip.edit.CLIP_SPEED_RANGE
import dev.jordond.filmstrip.edit.Clip
import dev.jordond.filmstrip.edit.ClipSpeed
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.EnvelopePoint
import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.edit.Track
import dev.jordond.filmstrip.edit.TrackContent
import dev.jordond.filmstrip.edit.audioEffectsOf
import dev.jordond.filmstrip.edit.clipOf
import dev.jordond.filmstrip.edit.compositionOf
import dev.jordond.filmstrip.edit.effectsOf
import dev.jordond.filmstrip.edit.outputLengthOf
import dev.jordond.filmstrip.edit.trackOf
import dev.jordond.filmstrip.effect.EffectId
import dev.jordond.filmstrip.effect.EffectSpec
import dev.jordond.filmstrip.effect.EffectStage
import dev.jordond.filmstrip.geometry.Fill
import dev.jordond.filmstrip.media.AudioTrackId
import dev.jordond.filmstrip.media.ImageSource
import dev.jordond.filmstrip.media.MediaSource
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import kotlin.test.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class CompositionModelTest {
  @Test
  fun clipsWrittenWithoutATrackLandOnThePrimaryOne() {
    val composition =
      compositionOf {
        clip(source("a")) { trim(0.milliseconds, 1_000.milliseconds) }
        clip(source("b")) { trim(0.milliseconds, 2_000.milliseconds) }
      }

    composition.tracks.size shouldBe 1
    composition.clips.size shouldBe 2
    composition.tracks.first().content shouldBe TrackContent.AudioAndVideo
  }

  @Test
  fun anEditWrittenEntirelyAsTracksGetsNoEmptyLeadingOne() {
    val composition =
      compositionOf {
        track(TrackContent.Video) { clip(source("pip")) { trim(0.milliseconds, 1_000.milliseconds) } }
      }

    composition.tracks.size shouldBe 1
    composition.tracks.first().content shouldBe TrackContent.Video
  }

  @Test
  fun theDurationIsTheLongestNonLoopingTrack() {
    val composition =
      compositionOf {
        clip(source("main")) { trim(0.milliseconds, 5_000.milliseconds) }
        track(TrackContent.Video) { clip(source("pip")) { trim(0.milliseconds, 9_000.milliseconds) } }
      }

    composition.duration shouldBe 9_000.milliseconds
  }

  @Test
  fun aLoopingTrackNeverDecidesTheDuration() {
    val composition =
      compositionOf {
        clip(source("main")) { trim(0.milliseconds, 5_000.milliseconds) }
        track(TrackContent.Audio) {
          clip(source("music")) { trim(0.milliseconds, 180_000.milliseconds) }
          looping()
        }
      }

    composition.duration shouldBe 5_000.milliseconds
  }

  @Test
  fun anEditWhereEveryTrackLoopsHasNothingToBoundIt() {
    val composition =
      compositionOf {
        track(TrackContent.Audio) {
          clip(source("music")) { trim(0.milliseconds, 180_000.milliseconds) }
          looping()
        }
      }

    composition.duration.shouldBeNull()
  }

  @Test
  fun anOpenEndedTrimLeavesTheDurationUnknown() {
    val composition = compositionOf { clip(source("a")) }

    composition.duration.shouldBeNull()
  }

  @Test
  fun aTrackStartOffsetPushesItsEnd() {
    val composition =
      compositionOf {
        clip(source("main")) { trim(0.milliseconds, 5_000.milliseconds) }
        track(TrackContent.Audio) {
          clip(source("sting")) { trim(0.milliseconds, 2_000.milliseconds) }
          start(4_000.milliseconds)
        }
      }

    composition.duration shouldBe 6_000.milliseconds
  }

  @Test
  fun audioLevelsAreDeclaredAtEveryScopeTheyBelongTo() {
    val composition =
      compositionOf {
        clip(source("dialogue")) {
          trim(0.milliseconds, 5_000.milliseconds)
          audio(AudioLevel.Mute)
        }
        track(TrackContent.Audio) {
          clip(source("music")) { trim(0.milliseconds, 5_000.milliseconds) }
          audio(AudioLevel.Volume(0.3f))
        }
      }

    composition.clips.first().audio shouldBe AudioLevel.Mute
    composition.tracks[1].audio shouldBe AudioLevel.Volume(0.3f)
    composition.tracks.first().audio shouldBe AudioLevel.Inherit
  }

  @Test
  fun aFadeIsStoredApartFromTheLevelItRamps() {
    val composition =
      compositionOf {
        clip(source("dialogue")) { trim(0.milliseconds, 5_000.milliseconds) }
        track(TrackContent.Audio) {
          clip(source("music")) { trim(0.milliseconds, 5_000.milliseconds) }
          audio(AudioLevel.Volume(0.3f))
          fadeIn(1_000.milliseconds)
          fadeOut(2_000.milliseconds)
        }
      }

    val track = composition.tracks[1]
    track.audio shouldBe AudioLevel.Volume(0.3f)
    track.fadeIn shouldBe 1_000.milliseconds
    track.fadeOut shouldBe 2_000.milliseconds
  }

  @Test
  fun whereAFadeIsWrittenAgainstTheVolumeMakesNoDifference() {
    val before =
      compositionOf {
        clip(source("a")) {
          fadeIn(1_000.milliseconds)
          audio(AudioLevel.Volume(0.5f))
        }
      }
    val after =
      compositionOf {
        clip(source("a")) {
          audio(AudioLevel.Volume(0.5f))
          fadeIn(1_000.milliseconds)
        }
      }

    after.clips.first() shouldBe before.clips.first()
  }

  @Test
  fun aFadeLeavesAHandWrittenEnvelopeAlone() {
    val envelope =
      AudioLevel.Envelope(listOf(EnvelopePoint(0.milliseconds, 1f), EnvelopePoint(2_000.milliseconds, 0.5f)))
    val composition =
      compositionOf {
        clip(source("a")) {
          trim(0.milliseconds, 2_000.milliseconds)
          audio(envelope)
          fadeIn(1_000.milliseconds)
        }
      }

    val clip = composition.clips.first()
    clip.audio shouldBe envelope
    clip.fadeIn shouldBe 1_000.milliseconds
  }

  @Test
  fun aLoopingTrackStillCarriesItsFadeOut() {
    val composition =
      compositionOf {
        clip(source("a")) { trim(0.milliseconds, 5_000.milliseconds) }
        track(TrackContent.Audio) {
          clip(source("music")) { trim(0.milliseconds, 1_000.milliseconds) }
          fadeIn(500.milliseconds)
          fadeOut(500.milliseconds)
          looping()
        }
      }

    val track = composition.tracks[1]
    track.fadeIn shouldBe 500.milliseconds
    track.fadeOut shouldBe 500.milliseconds
  }

  @Test
  fun withClipsReplacesThePrimaryTrackAndLeavesTheRestAlone() {
    val composition =
      compositionOf {
        clip(source("a")) { trim(0.milliseconds, 1_000.milliseconds) }
        track(TrackContent.Audio) { clip(source("music")) { trim(0.milliseconds, 1_000.milliseconds) } }
      }

    val replaced = composition.withClips(listOf(composition.clips.first().withTrim(null)))

    replaced.tracks.size shouldBe 2
    replaced.clips
      .first()
      .trim
      .shouldBeNull()
    replaced.tracks[1] shouldBe composition.tracks[1]
  }

  @Test
  fun withClipsWithTracksWithEffectsAndWithAudioAllPreserveTheFill() {
    val fill = Fill.Blurred(radius = 0.1f, dim = 0.5f)
    val composition =
      compositionOf {
        clip(source("main")) { trim(0.milliseconds, 1_000.milliseconds) }
        fill(fill)
      }

    composition.withClips(composition.clips).fill shouldBe fill
    composition.withTracks(composition.tracks).fill shouldBe fill
    composition.withEffects(composition.effects).fill shouldBe fill
    composition.withAudio(composition.audio).fill shouldBe fill
  }

  @Test
  fun fillSetOnTheBuilderReachesBuild() {
    val composition = compositionOf { fill(Fill.White) }

    composition.fill shouldBe Fill.White
  }

  @Test
  fun `a clip's duration is its output length at speed`() {
    listOf(CLIP_SPEED_RANGE.start, 0.7, 1.5, CLIP_SPEED_RANGE.endInclusive).forEach { speed ->
      val clip = Clip(source("a"), TimeRange.of(1.seconds, 4.seconds), speed = ClipSpeed.Constant(speed))

      clip.duration shouldBe outputLengthOf(3.seconds, speed)
    }
  }

  @Test
  fun `a track and a composition add up output lengths at speed`() {
    val slow = Clip(source("a"), TimeRange.of(1.seconds, 4.seconds), speed = ClipSpeed.Constant(0.7))
    val fast = Clip(source("b"), TimeRange.of(Duration.ZERO, 3.seconds), speed = ClipSpeed.Constant(1.5))
    val expected = outputLengthOf(3.seconds, 0.7) + outputLengthOf(3.seconds, 1.5)

    Track(listOf(slow, fast)).duration shouldBe expected
    Composition(listOf(Track(listOf(slow, fast)))).duration shouldBe expected
  }

  @Test
  fun `a still's duration does not divide by its speed`() {
    val still =
      Clip(MediaSource.Image(ImageSource.ofPath("/fixtures/still.jpg"), 5.seconds), speed = ClipSpeed.Constant(2.0))

    still.duration shouldBe 5.seconds
  }

  @Test
  fun `the clip builder carries a speed`() {
    clipOf(source("a")) { speed(0.7) }.speed shouldBe ClipSpeed.Constant(0.7)
    clipOf(source("a")).speed shouldBe ClipSpeed.Normal
  }

  @Test
  fun `the clip builder carries an audio track`() {
    clipOf(source("a")) { audioTrack(AudioTrackId(3)) }.audioTrack shouldBe AudioTrackId(3)
    clipOf(source("a")).audioTrack.shouldBeNull()
  }

  @Test
  fun `built and block clips land on one list in call order`() {
    val built = clipOf(source("built"))
    val composition =
      compositionOf {
        clip(source("first"))
        clip(built)
        clip(source("last"))
      }
    val track =
      trackOf {
        clip(built)
        clip(source("last"))
      }

    composition.clips.map { it.source } shouldContainExactly listOf(source("first"), source("built"), source("last"))
    track.clips.map { it.source } shouldContainExactly listOf(source("built"), source("last"))
  }

  @Test
  fun `built and block tracks land on one list in call order`() {
    val music = trackOf(TrackContent.Audio) { clip(source("music")) }
    val composition =
      compositionOf {
        clip(source("a"))
        track(music)
        track(TrackContent.Audio) { clip(source("voice")) }
      }

    composition.tracks.drop(1).map { it.clips.single().source } shouldContainExactly
      listOf(source("music"), source("voice"))
  }

  @Test
  fun `built and block effects land on one list in call order on every builder`() {
    val clip =
      clipOf(source("a")) {
        effects(listOf(First))
        effects { add(Second) }
        audioEffects { add(Loud) }
        audioEffects(listOf(Quiet))
      }
    val track =
      trackOf {
        effects { add(First) }
        effects(listOf(Second))
        audioEffects(listOf(Loud))
        audioEffects { add(Quiet) }
      }
    val composition =
      compositionOf {
        effects(listOf(First))
        effects { add(Second) }
        audioEffects { add(Loud) }
        audioEffects(listOf(Quiet))
      }

    listOf(clip.effects, track.effects, composition.effects).forEach { it shouldContainExactly listOf(First, Second) }
    listOf(clip.audioEffects, track.audioEffects, composition.audioEffects).forEach {
      it shouldContainExactly listOf(Loud, Quiet)
    }
  }

  @Test
  fun `start sets when a track starts`() {
    trackOf { start(2.seconds) }.start shouldBe 2.seconds
  }

  @Test
  fun `an empty block builds the model's own defaults`() {
    clipOf(source("a")) shouldBe Clip(source("a"))
    trackOf {} shouldBe Track(emptyList())
    trackOf(TrackContent.Audio) {} shouldBe Track(emptyList(), content = TrackContent.Audio)
    compositionOf { clip(source("a")) } shouldBe Composition(listOf(Track(listOf(Clip(source("a"))))))
  }

  @Test
  fun `a clip block sets what the withers set`() {
    clipOf(source("a")) {
      fadeIn(1.seconds)
      snapWithin(100.milliseconds)
    } shouldBe Clip(source("a")).withFadeIn(1.seconds).withSnapWithin(100.milliseconds)
  }

  @Test
  fun `effectsOf keeps the order effects were added in`() {
    effectsOf {
      add(Second)
      add(First)
    } shouldContainExactly listOf(Second, First)
    audioEffectsOf {
      add(Quiet)
      add(Loud)
    } shouldContainExactly listOf(Quiet, Loud)
  }

  private fun source(name: String): MediaSource = MediaSource.ofPath("/fixtures/$name.mp4")

  private object First : EffectSpec {
    override val id = EffectId("test.first")
    override val stage = EffectStage.Color
  }

  private object Second : EffectSpec {
    override val id = EffectId("test.second")
    override val stage = EffectStage.Color
  }

  private object Loud : AudioEffectSpec {
    override val id = EffectId("test.loud")
  }

  private object Quiet : AudioEffectSpec {
    override val id = EffectId("test.quiet")
  }
}
