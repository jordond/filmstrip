package dev.jordond.filmstrip.player

import dev.jordond.filmstrip.Filmstrip
import dev.jordond.filmstrip.player.contract.awaitContract
import dev.jordond.filmstrip.player.contract.contractTest
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.launch
import platform.AVFoundation.AVPlayerLayer
import kotlin.test.Test

class AvPreviewSurfaceMacosMediaTest {
  init {
    pumpMainRunLoopDuringContracts()
  }

  @Test
  fun `a layer attached to an AVFoundation preview reports the first frame it shows`() =
    contractTest { scope ->
      val player = Filmstrip { playerBackend() }.preview(appleFixtureComposition())
      val events = mutableListOf<PlaybackEvent>()
      val collector = scope.launch { player.events.collect { events += it } }
      try {
        val layer = AVPlayerLayer()

        val handle = player.attachPreviewLayer(layer)
        awaitContract("the layer to show the first frame") { PlaybackEvent.FirstFrameRendered in events }
        layer.player.shouldNotBeNull()

        handle.cancel()
        handle.cancel()
        awaitContract("the layer to let go of the player") { layer.player == null }
        events.count { it == PlaybackEvent.FirstFrameRendered } shouldBe 1
      } finally {
        collector.cancel()
        player.close()
      }
    }
}
