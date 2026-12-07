package dev.jordond.filmstrip.compose

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.neverEqualPolicy
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runComposeUiTest
import dev.jordond.filmstrip.color.ArgbColor
import dev.jordond.filmstrip.edit.AudioLevel
import dev.jordond.filmstrip.edit.Clip
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.LayerPlacement
import dev.jordond.filmstrip.edit.Track
import dev.jordond.filmstrip.edit.TransitionKind
import dev.jordond.filmstrip.edit.clipOf
import dev.jordond.filmstrip.edit.compositionOf
import dev.jordond.filmstrip.edit.trackOf
import dev.jordond.filmstrip.effect.EffectSpec
import dev.jordond.filmstrip.effects.color.Sepia
import dev.jordond.filmstrip.effects.overlay.ImageOverlay
import dev.jordond.filmstrip.effects.overlay.OverlayPosition
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.geometry.Corner
import dev.jordond.filmstrip.geometry.Fill
import dev.jordond.filmstrip.geometry.NormalizedRect
import dev.jordond.filmstrip.media.ImageSource
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.player.VideoPlayer
import dev.jordond.filmstrip.style.TextStyle
import dev.jordond.filmstrip.testing.FakeVideoPlayer
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.test.TestScope
import kotlin.test.Test
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalTestApi::class)
class StabilityProbeTest {
  @Test
  fun aCompositionEqualToTheLastSkips() =
    skips({
      compositionOf { clip(MediaSource.ofPath(PATH)) }
    }) { CompositionProbe(it) }

  @Test
  fun aTrackEqualToTheLastSkips() = skips({ trackOf { clip(MediaSource.ofPath(PATH)) } }) { TrackProbe(it) }

  @Test
  fun aClipEqualToTheLastSkips() =
    skips({
      clipOf(MediaSource.ofPath(PATH)) {
        speed(2.0)
        transitionIn(TransitionKind.FadeThrough(), 1.seconds)
        transitionOut(TransitionKind.FadeThrough(), 1.seconds)
      }
    }) { ClipProbe(it) }

  @Test
  fun aFillEqualToTheLastSkips() = skips({ Fill.Solid(ArgbColor(0xFF1E90FF)) }) { FillProbe(it) }

  @Test
  fun aLayerPlacementEqualToTheLastSkips() =
    skips({ LayerPlacement(NormalizedRect(0.1f, 0.1f, 0.5f, 0.5f), 0.5f) }) { LayerPlacementProbe(it) }

  @Test
  fun aPathSourceEqualToTheLastSkips() = skips({ MediaSource.ofPath(PATH) }) { SourceProbe(it) }

  @Test
  fun aBytesSourceEqualToTheLastSkips() = skips({ MediaSource.ofBytes(byteArrayOf(1, 2, 3)) }) { SourceProbe(it) }

  @Test
  fun aTextStyleEqualToTheLastSkips() = skips({ TextStyle(fontSize = 0.1f) }) { TextStyleProbe(it) }

  @Test
  fun aVolumeEqualToTheLastSkips() = skips({ AudioLevel.Volume(0.5f) }) { AudioLevelProbe(it) }

  @Test
  fun anExportSpecEqualToTheLastSkips() = skips({ ExportSpec(heightPx = 720) }) { ExportSpecProbe(it) }

  @Test
  fun anImageOverlayEqualToTheLastSkips() =
    skips({ ImageOverlay(ImageSource.ofPath(PATH), OverlayPosition.Corner(Corner.TopEnd)) }) { ImageOverlayProbe(it) }

  @Test
  fun aColourEffectEqualToTheLastSkips() = skips({ Sepia(0.5f) }) { SepiaProbe(it) }

  @Test
  fun anEffectSpecEqualToTheLastSkips() = skips({ Sepia(0.5f) }) { EffectSpecProbe(it) }

  @Test
  fun theSamePlayerSkips() {
    val player = FakeVideoPlayer(TestScope(), duration = 2.seconds)
    skips({ player }) { PlayerProbe(it) }
  }

  private fun <T : Any> skips(
    make: () -> T,
    probe: @Composable Runs.(T) -> Unit,
  ) = runComposeUiTest {
    val runs = Runs()
    var value by mutableStateOf(make(), neverEqualPolicy())
    setContent { runs.probe(value) }
    waitForIdle()

    val next = make()
    next shouldBe value
    value = next
    waitForIdle()

    runs.count shouldBe 1
  }

  class Runs {
    var count: Int = 0
    var last: Any? = null

    fun seen(value: Any) {
      count++
      last = value
    }
  }

  private companion object {
    const val PATH = "clip.mp4"
  }
}

@Composable
private fun StabilityProbeTest.Runs.CompositionProbe(value: Composition) {
  seen(value)
}

@Composable
private fun StabilityProbeTest.Runs.TrackProbe(value: Track) {
  seen(value)
}

@Composable
private fun StabilityProbeTest.Runs.ClipProbe(value: Clip) {
  seen(value)
}

@Composable
private fun StabilityProbeTest.Runs.FillProbe(value: Fill) {
  seen(value)
}

@Composable
private fun StabilityProbeTest.Runs.LayerPlacementProbe(value: LayerPlacement) {
  seen(value)
}

@Composable
private fun StabilityProbeTest.Runs.SourceProbe(value: MediaSource) {
  seen(value)
}

@Composable
private fun StabilityProbeTest.Runs.TextStyleProbe(value: TextStyle) {
  seen(value)
}

@Composable
private fun StabilityProbeTest.Runs.AudioLevelProbe(value: AudioLevel) {
  seen(value)
}

@Composable
private fun StabilityProbeTest.Runs.ExportSpecProbe(value: ExportSpec) {
  seen(value)
}

@Composable
private fun StabilityProbeTest.Runs.ImageOverlayProbe(value: ImageOverlay) {
  seen(value)
}

@Composable
private fun StabilityProbeTest.Runs.SepiaProbe(value: Sepia) {
  seen(value)
}

@Composable
private fun StabilityProbeTest.Runs.EffectSpecProbe(value: EffectSpec) {
  seen(value)
}

@Composable
private fun StabilityProbeTest.Runs.PlayerProbe(value: VideoPlayer) {
  seen(value)
}
