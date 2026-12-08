package dev.jordond.filmstrip.player

import dev.jordond.filmstrip.avfoundation.internal.composition.AvComposition
import dev.jordond.filmstrip.avfoundation.internal.time.toDuration
import dev.jordond.filmstrip.player.contract.EngineUnderTest
import dev.jordond.filmstrip.player.contract.Interruption
import dev.jordond.filmstrip.player.internal.AvPlayerEngine
import dev.jordond.filmstrip.player.internal.AvPreviewPlanner
import dev.jordond.filmstrip.player.internal.previewItem
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import platform.AVFoundation.AVPlayerItem
import platform.AVFoundation.AVURLAsset
import platform.AVFoundation.currentItem
import platform.AVFoundation.currentTime
import platform.AVFoundation.rate
import platform.Foundation.NSURL
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

internal class AppleEngineUnderTest(
  scope: CoroutineScope,
  itemOf: (AvComposition) -> AVPlayerItem = ::previewItem,
  private val raise: (AvPlayerEngine, Interruption) -> Unit,
) : EngineUnderTest {
  override val engine: AvPlayerEngine =
    AvPlayerEngine(
      parent = scope,
      planner = AvPreviewPlanner(CONTRACT_COMPONENTS),
      config = PlayerConfig(),
      muted = true,
      itemOf = itemOf,
      keyReadDeadline = LOGIC_KEY_READ_DEADLINE,
    )

  override val platformLoads: Int get() = engine.platformLoads

  override val reportsPlatformDuration: Boolean = true

  override val platformDuration: Duration? get() = engine.platformDuration

  override suspend fun awaitQuiet() {
    engine.fence.awaitDrained()
    var last = restingClock() ?: return
    while (true) {
      delay(REST_CHECK)
      engine.fence.awaitDrained()
      val now = restingClock() ?: return
      if (now == last) return
      last = now
    }
  }

  @OptIn(ExperimentalForeignApi::class)
  private fun restingClock(): Duration? {
    val player = engine.platformPlayer
    if (player.rate != 0f) return null
    return player.currentItem?.currentTime()?.toDuration()
  }

  override fun stage(interruption: Interruption) {
    raise(engine, interruption)
  }
}

internal fun appleEngineFailingItsFirstItem(scope: CoroutineScope): AppleEngineUnderTest {
  var failed = false
  return AppleEngineUnderTest(
    scope = scope,
    itemOf = { composition ->
      if (failed) {
        previewItem(composition)
      } else {
        failed = true
        missingFileItem()
      }
    },
    raise = { _, interruption -> throw NotImplementedError("This engine raises nothing for $interruption.") },
  )
}

internal fun missingFileItem(): AVPlayerItem =
  AVPlayerItem(asset = AVURLAsset(NSURL.fileURLWithPath(appleFixtureClip() + ".absent"), null))

private val REST_CHECK: Duration = 32.milliseconds
