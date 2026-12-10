@file:OptIn(InternalFilmstripApi::class, ExperimentalFilmstripApi::class)

package dev.jordond.filmstrip.sample

import dev.jordond.filmstrip.ExperimentalFilmstripApi
import dev.jordond.filmstrip.Filmstrip
import dev.jordond.filmstrip.FilmstripError
import dev.jordond.filmstrip.InternalFilmstripApi
import dev.jordond.filmstrip.edit.AudioLevel
import dev.jordond.filmstrip.edit.CompositionDiff
import dev.jordond.filmstrip.edit.LayerPlacement
import dev.jordond.filmstrip.edit.TrackContent
import dev.jordond.filmstrip.edit.Transition
import dev.jordond.filmstrip.edit.TransitionKind
import dev.jordond.filmstrip.edit.compositionOf
import dev.jordond.filmstrip.edit.diff
import dev.jordond.filmstrip.geometry.NormalizedRect
import dev.jordond.filmstrip.media.MediaInfo
import dev.jordond.filmstrip.media.MediaProber
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.media.ProbeResult
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlin.test.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class TrackEditTest {
  @Test
  fun `a looping audio track starting late at half volume builds the track the library writes`() {
    val sequence = Sequence()
    sequence.addProbed(FIRST, 10.seconds)
    val track =
      sequence.addTrack("music").apply {
        startSeconds = 1.5f
        looping = true
        gain = 0.5f
        fadeInSeconds = 0.5f
        fadeOutSeconds = 1.25f
      }
    sequence.addTo(track, ClipContent.Video(MUSIC), "music")

    EditState().composition(sequence).tracks shouldContainExactly
      compositionOf {
        clip(FIRST)
        track(TrackContent.Audio) {
          clip(MUSIC)
          start(1500.milliseconds)
          looping()
          audio(AudioLevel.Volume(0.5f))
          fadeIn(500.milliseconds)
          fadeOut(1250.milliseconds)
        }
      }.tracks
  }

  @Test
  fun `a video layer builds the placement its sliders hold`() {
    val sequence = Sequence()
    sequence.addProbed(FIRST, 10.seconds)
    val layer =
      sequence.addTrack("layer", TrackKind.VideoLayer).apply {
        rectX = 0.25f
        rectY = 0.3f
        rectWidth = 0.4f
        rectHeight = 0.35f
        opacity = 0.5f
      }
    sequence.addTo(layer, ClipContent.Video(MUSIC), "layer")

    EditState().composition(sequence).tracks shouldContainExactly
      compositionOf {
        clip(FIRST)
        track(TrackContent.AudioAndVideo) {
          placement(NormalizedRect(0.25f, 0.3f, 0.25f + 0.4f, 0.3f + 0.35f), 0.5f)
          clip(MUSIC)
        }
      }.tracks
  }

  @Test
  fun `a layer's clips carry their transitions and only the last carries an out edge`() {
    val sequence = Sequence()
    sequence.addProbed(FIRST, 10.seconds)
    val layer = sequence.addTrack("layer", TrackKind.VideoLayer)
    val one =
      sequence
        .addTo(
          layer,
          ClipContent.Video(MUSIC),
          "one",
        ).apply { probed(ProbeResult.Success(audio(6.seconds))) }
    val two =
      sequence
        .addTo(
          layer,
          ClipContent.Video(MUSIC),
          "two",
        ).apply { probed(ProbeResult.Success(audio(4.seconds))) }
    one.transition = Transition(TransitionKind.Dissolve, 1.seconds)
    one.transitionOut = Transition(TransitionKind.Dissolve, 1.seconds)
    two.transition = Transition(TransitionKind.Dissolve, 2.seconds)
    two.transitionOut = Transition(TransitionKind.Dissolve, 500.milliseconds)

    val clips = EditState().composition(sequence).tracks[1].clips

    clips[0].transitionIn shouldBe one.transition
    clips[0].transitionOut shouldBe null
    clips[1].transitionIn shouldBe two.transition
    clips[1].transitionOut shouldBe two.transitionOut
  }

  @Test
  fun `a layer's room for a transition leaves what its neighbours use and is its own to the primary's`() {
    val sequence = Sequence()
    sequence.addProbed(FIRST, 3.seconds)
    val layer = sequence.addTrack("layer", TrackKind.VideoLayer)
    val one =
      sequence
        .addTo(
          layer,
          ClipContent.Video(MUSIC),
          "one",
        ).apply { probed(ProbeResult.Success(audio(6.seconds))) }
    val two =
      sequence
        .addTo(
          layer,
          ClipContent.Video(MUSIC),
          "two",
        ).apply { probed(ProbeResult.Success(audio(4.seconds))) }
    two.transition = Transition(TransitionKind.Dissolve, 1.seconds)

    layer.transitionRoom(one.id) shouldBe 5.seconds
    layer.transitionRoom(two.id) shouldBe 4.seconds
    layer.transitionOutRoom(two.id) shouldBe 3.seconds
    sequence.transitionRoom(one.id) shouldBe Duration.ZERO
  }

  @Test
  fun `a layer preset fills the rect sliders and an audio bed has no placement`() {
    val sequence = Sequence()
    sequence.addProbed(FIRST, 10.seconds)
    val bed = sequence.addTrack("music")
    sequence.addTo(bed, ClipContent.Video(MUSIC), "music")
    val layer = sequence.addTrack("layer", TrackKind.VideoLayer)
    sequence.addTo(layer, ClipContent.Video(MUSIC), "layer")
    val half = layerPresets.first { it.name == "Right half" }

    layer.place(half.rect)

    layer.rect shouldBe half.rect
    val tracks = EditState().composition(sequence).tracks
    tracks[1].content shouldBe TrackContent.Audio
    tracks[1].placement shouldBe null
    tracks[2].placement shouldBe LayerPlacement(half.rect, 1f)
  }

  @Test
  fun `an opacity slider through zero and back changes parameters only`() {
    val sequence = Sequence()
    sequence.addProbed(FIRST, 10.seconds)
    val layer = sequence.addTrack("layer", TrackKind.VideoLayer).apply { opacity = 0.5f }
    sequence.addTo(layer, ClipContent.Video(MUSIC), "layer")
    val half = EditState().composition(sequence)

    layer.opacity = 0f
    val hidden = EditState().composition(sequence)
    layer.opacity = 0.5f
    val back = EditState().composition(sequence)

    diff(half, hidden) shouldBe CompositionDiff.ParametersOnly
    diff(hidden, back) shouldBe CompositionDiff.ParametersOnly
    diff(half, back) shouldBe CompositionDiff.Equal
  }

  @Test
  fun `a looping track does not lengthen the edit and a timed one that runs past it does`() {
    val sequence = Sequence()
    sequence.addProbed(FIRST, 10.seconds)
    val alone = sequence.duration
    val track = sequence.addTrack("music").apply { startSeconds = 4.5f }
    sequence.addTo(track, ClipContent.Video(MUSIC), "music").probed(ProbeResult.Success(audio(8.seconds)))

    sequence.duration shouldBe
      compositionOf {
        clip(FIRST) { trim(0.seconds, 10.seconds) }
        track(TrackContent.Audio) {
          clip(MUSIC) { trim(0.seconds, 8.seconds) }
          start(4500.milliseconds)
        }
      }.duration
    sequence.duration shouldBe 12500.milliseconds

    track.looping = true
    sequence.duration shouldBe alone
  }

  @Test
  fun `a track with nothing readable on it is left out of the edit`() {
    val sequence = Sequence()
    sequence.addProbed(FIRST, 10.seconds)
    val track = sequence.addTrack("music")

    EditState().composition(sequence).tracks shouldHaveSize 1

    sequence.addTo(track, ClipContent.Video(MUSIC), "music").probed(ProbeResult.Failure(UNREADABLE))
    EditState().composition(sequence).tracks shouldHaveSize 1
  }

  @Test
  fun `removing a track and clearing the sequence drop its clips`() {
    val sequence = Sequence()
    sequence.addProbed(FIRST, 10.seconds)
    val track = sequence.addTrack("music")
    sequence.addTo(track, ClipContent.Video(MUSIC), "music")

    sequence.removeTrack(track.id)
    sequence.tracks.shouldBeEmpty()

    sequence.addTrack("again")
    sequence.clear()
    sequence.tracks.shouldBeEmpty()
  }

  @Test
  fun `a session probes the file it lays on a new track and forgets the track on request`() {
    val state =
      SampleAppState(
        filmstrip =
          Filmstrip {
            autoRegister(false)
            addMediaProberFactory {
              MediaProber {
                ProbeResult.Success(MediaInfo(8.seconds, SampleSessionTest.SOURCE_TRACK, emptyList(), true))
              }
            }
          },
        scope = CoroutineScope(Dispatchers.Unconfined),
      )
    state.addClip(FIRST, "first.mp4")

    state.addTrack(MUSIC, "music.m4a", looping = true)

    val track = state.sequence.tracks.single()
    track.looping shouldBe true
    track.clips.single().duration shouldBe 8.seconds
    state.sequence.clips shouldHaveSize 1
    state.composition()!!.tracks shouldHaveSize 2

    state.removeTrack(track.id)
    state.composition()!!.tracks shouldHaveSize 1
  }

  private companion object {
    val FIRST = MediaSource.ofPath("/tmp/first.mp4")
    val MUSIC = MediaSource.ofPath("/tmp/music.m4a")
    val UNREADABLE = FilmstripError.SourceUnreadable("music.m4a", "no")

    fun audio(duration: Duration): MediaInfo = MediaInfo(duration, null, emptyList(), true)
  }
}
