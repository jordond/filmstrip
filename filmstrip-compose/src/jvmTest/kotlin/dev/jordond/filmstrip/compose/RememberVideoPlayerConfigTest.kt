package dev.jordond.filmstrip.compose

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.export.HdrMode
import dev.jordond.filmstrip.player.PlayerConfig
import dev.jordond.filmstrip.player.PreviewQualityPolicy
import dev.jordond.filmstrip.player.VideoPlayer
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeSameInstanceAs
import kotlinx.coroutines.test.runTest
import kotlin.test.Test

class RememberVideoPlayerConfigTest {
  @Test
  fun `a changed config reaches the same player and leaves the playhead alone`() =
    runTest {
      val engine = RecordingEngine()
      val filmstrip = filmstripWith(engine)
      val composition = testComposition("first.mp4")
      val toneMapped = ExportSpec(hdr = HdrMode.ToneMapToSdr)
      var config by mutableStateOf(PlayerConfig())
      val players = mutableListOf<VideoPlayer>()

      val runtime = ComposeRuntime(this)
      runtime.setContent {
        players += rememberVideoPlayer(filmstrip, composition, config)
      }
      val loads = engine.loads.size

      config = PlayerConfig(PreviewQualityPolicy.CapHeight(360), toneMapped)
      runtime.settle()

      players.last() shouldBeSameInstanceAs players.first()
      engine.exportSpecs.last() shouldBe toneMapped
      engine.policies.last() shouldBe PreviewQualityPolicy.CapHeight(360)
      engine.loads.size shouldBe loads
      engine.seeks.shouldBeEmpty()

      runtime.dispose()
    }

  @Test
  fun `a change to one field sends only that field, and a change to both sends one of each`() =
    runTest {
      val engine = RecordingEngine()
      val filmstrip = filmstripWith(engine)
      val composition = testComposition("first.mp4")
      val toneMapped = ExportSpec(hdr = HdrMode.ToneMapToSdr)
      var config by mutableStateOf(PlayerConfig())

      val runtime = ComposeRuntime(this)
      runtime.setContent { rememberVideoPlayer(filmstrip, composition, config) }
      val specs = engine.exportSpecs.size
      val policies = engine.policies.size

      config = config.withQualityPolicy(PreviewQualityPolicy.CapHeight(360))
      runtime.settle()

      engine.policies.size shouldBe policies + 1
      engine.exportSpecs.size shouldBe specs

      config = PlayerConfig(PreviewQualityPolicy.CapHeight(480), toneMapped)
      runtime.settle()

      engine.policies.size shouldBe policies + 2
      engine.exportSpecs.size shouldBe specs + 1

      runtime.dispose()
    }
}
