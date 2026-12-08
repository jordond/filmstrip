package dev.jordond.filmstrip.sample

import dev.jordond.filmstrip.Filmstrip
import dev.jordond.filmstrip.InternalFilmstripApi
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.MediaInfo
import dev.jordond.filmstrip.media.MediaProber
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.media.ProbeResult
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlin.test.Test
import kotlin.time.Duration.Companion.seconds

@OptIn(InternalFilmstripApi::class)
class MonitorVolumeTest {
  @Test
  fun `the control shows only when the player can monitor`() {
    stateWith(ReportingEngine(SIZE, monitors = false)).preview.canMonitor shouldBe false
    stateWith(ReportingEngine(SIZE, monitors = true)).preview.canMonitor shouldBe true
  }

  @Test
  fun `a level is clamped, recorded and handed to the player`() {
    val engine = ReportingEngine(SIZE, monitors = true)
    val state = stateWith(engine)

    state.preview.changeMonitorVolume(0.4f)
    state.preview.changeMonitorVolume(3f)

    state.preview.monitorVolume shouldBe 1f
    engine.volumes.takeLast(2) shouldBe listOf(0.4f, 1f)
  }

  @Test
  fun `a player opened again starts at the level that was set`() {
    val engine = ReportingEngine(SIZE, monitors = true)
    val state = stateWith(engine)
    state.preview.changeMonitorVolume(0.25f)

    state.preview.start()

    engine.volumes.last() shouldBe 0.25f
  }

  private fun stateWith(engine: ReportingEngine): SampleAppState {
    val state =
      SampleAppState(
        filmstrip =
          Filmstrip {
            autoRegister(false)
            addMediaProberFactory {
              MediaProber {
                ProbeResult.Success(
                  MediaInfo(5.seconds, SampleSessionTest.SOURCE_TRACK, emptyList(), true),
                )
              }
            }
            addPlayerEngineFactory { _, _ -> engine }
          },
        scope = CoroutineScope(Dispatchers.Unconfined),
      )
    state.onPicked(MediaSource.ofPath("/tmp/clip.mp4"), "clip.mp4")
    state.preview.start()
    return state
  }

  private companion object {
    val SIZE = Size(640, 360)
  }
}
