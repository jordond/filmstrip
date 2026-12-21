package dev.jordond.filmstrip.player

import dev.jordond.filmstrip.capability.DeviceCapabilities
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.player.contract.EngineUnderTest
import dev.jordond.filmstrip.player.contract.Interruption
import dev.jordond.filmstrip.player.internal.BrowserPlayerEngine
import dev.jordond.filmstrip.player.internal.BrowserPreviewPlanner
import dev.jordond.filmstrip.transform.internal.KeyAsk
import dev.jordond.filmstrip.transform.internal.SyncNeighbours
import dev.jordond.filmstrip.webcodecs.internal.preview.BrowserPreview
import dev.jordond.filmstrip.webcodecs.internal.preview.PreviewFrame
import kotlinx.coroutines.CoroutineScope
import kotlin.time.Duration

internal class WebEngineUnderTest(
  scope: CoroutineScope,
  readDevice: (suspend () -> DeviceCapabilities)? = null,
  config: PlayerConfig = PlayerConfig(),
  drawFirstFrame: suspend (preview: BrowserPreview, at: Duration) -> Boolean = { preview, at ->
    preview.frameAt(at) != null
  },
  readNeighbours: suspend (preview: BrowserPreview, source: MediaSource, ask: KeyAsk) -> SyncNeighbours? =
    { preview, source, ask -> preview.syncNeighbours(source, ask) },
  drawShuttleFrame: suspend (preview: BrowserPreview, at: Duration) -> PreviewFrame? = { preview, at ->
    preview.frameAt(at)
  },
  keyReadDeadline: Duration = LOGIC_KEY_READ_DEADLINE,
) : EngineUnderTest {
  override val engine: BrowserPlayerEngine =
    BrowserPlayerEngine(
      parent = scope,
      planner = BrowserPreviewPlanner(CONTRACT_COMPONENTS, readDevice),
      config = config,
      drawFirstFrame = drawFirstFrame,
      readNeighbours = readNeighbours,
      keyReadDeadline = keyReadDeadline,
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
