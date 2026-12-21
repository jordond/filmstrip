@file:OptIn(InternalFilmstripApi::class, ExperimentalFilmstripApi::class)

package dev.jordond.filmstrip.sample.playground

import dev.jordond.filmstrip.ExperimentalFilmstripApi
import dev.jordond.filmstrip.InternalFilmstripApi
import dev.jordond.filmstrip.edit.CompositionDiff
import dev.jordond.filmstrip.edit.LayerPlacement
import dev.jordond.filmstrip.edit.TrackContent
import dev.jordond.filmstrip.edit.TransitionEdge
import dev.jordond.filmstrip.edit.TransitionKind
import dev.jordond.filmstrip.edit.diff
import dev.jordond.filmstrip.media.MediaSource
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import kotlin.test.Test
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class LayerSettingsTest {
  private val primary = MediaSource.ofUri("file:///first.mp4")
  private val layer = MediaSource.ofUri("file:///second.mp4")

  @Test
  fun `the edit lays the second clip as a silent layer in the chosen rect at the chosen opacity`() {
    val settings = LayerSettings(LayerSpot.BottomLeft, opacity = 0.5f, start = 2.seconds)

    val track = layersEdit(primary, layer, settings).tracks[1]

    track.content shouldBe TrackContent.Video
    track.start shouldBe 2.seconds
    track.placement shouldBe LayerPlacement(LayerSpot.BottomLeft.rect, 0.5f)
  }

  @Test
  fun `every spot is a rect inside the frame`() {
    LayerSpot.entries.forEach { it.rect.isValid.shouldBeTrue() }
  }

  @Test
  fun `a change of rect or opacity changes parameters only`() {
    val first = layersEdit(primary, layer, LayerSettings(opacity = 0.5f))

    diff(first, layersEdit(primary, layer, LayerSettings(opacity = 0f))) shouldBe CompositionDiff.ParametersOnly
    diff(first, layersEdit(primary, layer, LayerSettings(LayerSpot.LeftHalf, 0.5f))) shouldBe
      CompositionDiff.ParametersOnly
  }

  @Test
  fun `the code names the rect, the opacity and the start`() {
    val code = codeText(layersCode(LayerSettings(LayerSpot.TopRight, opacity = 0.75f, start = 1.seconds)))

    code shouldContain "track(TrackContent.Video) {"
    code shouldContain "start(1.seconds)"
    code shouldContain "placement(NormalizedRect(0.63f, 0.04f, 0.96f, 0.37f), opacity = 0.75f)"
  }

  @Test
  fun `the code leaves out a start of zero and a full opacity`() {
    val code = codeText(layersCode(LayerSettings(LayerSpot.Full, opacity = 1f, start = 0.seconds)))

    code shouldNotContain "start("
    code shouldNotContain "opacity"
    code shouldContain "placement(NormalizedRect(0f, 0f, 1f, 1f))"
  }

  @Test
  fun `the edit puts the chosen transitions on the layer's clip and none on the primary`() {
    val settings =
      LayerSettings(
        transitionIn = TransitionSettings(TransitionChoice.Wipe, TransitionEdge.Top),
        transitionOut = TransitionSettings(TransitionChoice.Dissolve, duration = 500.milliseconds),
      )

    val edit = layersEdit(primary, layer, settings)

    val clip = edit.tracks[1].clips.single()
    clip.transitionIn?.kind shouldBe TransitionKind.Wipe(TransitionEdge.Top)
    clip.transitionOut?.kind shouldBe TransitionKind.Dissolve
    clip.transitionOut?.duration shouldBe 500.milliseconds
    edit.tracks[0]
      .clips
      .single()
      .transitionIn shouldBe null
  }

  @Test
  fun `the code names a layer's edges through the transition code`() {
    val code =
      codeText(
        layersCode(
          LayerSettings(
            transitionIn = TransitionSettings(TransitionChoice.Slide, TransitionEdge.End),
            transitionOut = TransitionSettings(TransitionChoice.FadeThrough, duration = 500.milliseconds),
          ),
        ),
      )

    code shouldContain "transitionIn(TransitionKind.Slide(TransitionEdge.End), 1.seconds)"
    code shouldContain "transitionOut(TransitionKind.FadeThrough(ArgbColor.Black), 500.milliseconds)"
    code shouldContain "Needs @OptIn"
  }

  @Test
  fun `the code names no edge for a layer without transitions`() {
    val code = codeText(layersCode(LayerSettings()))

    code shouldNotContain "transitionIn"
    code shouldNotContain "transitionOut"
  }
}
