package dev.jordond.filmstrip.player

import dev.jordond.filmstrip.capability.DeviceCapabilities
import dev.jordond.filmstrip.player.contract.EngineUnderTest
import dev.jordond.filmstrip.player.contract.Interruption
import dev.jordond.filmstrip.player.internal.BrowserPlayerEngine
import dev.jordond.filmstrip.player.internal.BrowserPreviewPlanner
import dev.jordond.filmstrip.webcodecs.internal.preview.BrowserPreview
import dev.jordond.filmstrip.webcodecs.internal.preview.PreviewFrame
import kotlinx.coroutines.CoroutineScope
import kotlin.time.Duration

internal class WebEngineUnderTest(
  scope: CoroutineScope,
  readDevice: (suspend () -> DeviceCapabilities)? = null,
  drawFirstFrame: suspend (preview: BrowserPreview, at: Duration) -> Boolean = { preview, at ->
    preview.frameAt(at) != null
  },
  readSyncSample: suspend (preview: BrowserPreview, position: Duration) -> Duration = { preview, position ->
    preview.syncSampleAt(position)
  },
  drawShuttleFrame: suspend (preview: BrowserPreview, at: Duration) -> PreviewFrame? = { preview, at ->
    preview.frameAt(at)
  },
) : EngineUnderTest {
  override val engine: BrowserPlayerEngine =
    BrowserPlayerEngine(
      parent = scope,
      planner = BrowserPreviewPlanner(CONTRACT_COMPONENTS, readDevice),
      config = PlayerConfig(),
      drawFirstFrame = drawFirstFrame,
      readSyncSample = readSyncSample,
      drawShuttleFrame = drawShuttleFrame,
    )

  override val platformLoads: Int get() = engine.platformLoads

  override val platformDuration: Duration? get() = null

  override suspend fun awaitQuiet() {
    engine.awaitQuiet()
  }

  override fun stage(interruption: Interruption) {
    when (interruption) {
      Interruption.AutoplayBlocked -> engine.onAutoplayRefused()
      Interruption.AppBackgrounded -> engine.onPageHidden()
      else -> super.stage(interruption)
    }
  }
}
