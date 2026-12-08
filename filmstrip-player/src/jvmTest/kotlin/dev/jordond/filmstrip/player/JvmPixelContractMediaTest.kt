package dev.jordond.filmstrip.player

import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.effects.color.Brightness
import dev.jordond.filmstrip.player.contract.PixelFixture
import dev.jordond.filmstrip.player.contract.PlayerPixelContractTest
import dev.jordond.filmstrip.player.internal.FfmpegPlayerEngine
import dev.jordond.filmstrip.player.internal.FfmpegPreviewPlanner
import dev.jordond.filmstrip.test.TestFrame
import kotlinx.coroutines.CoroutineScope
import kotlin.time.Duration

class JvmPixelContractMediaTest : PlayerPixelContractTest() {
  override fun createEngine(scope: CoroutineScope): PlayerEngine =
    FfmpegPlayerEngine(
      parent = scope,
      planner = FfmpegPreviewPlanner(CONTRACT_COMPONENTS),
      config = PlayerConfig(),
      audio = null,
    )

  override val fixture: PixelFixture =
    PixelFixture(
      composition = jvmFixtureComposition(listOf(Brightness(DIM))),
      parameterChanged = jvmFixtureComposition(listOf(Brightness(BRIGHT))),
      positions = PROBE_POSITIONS,
    )

  override suspend fun exportFrame(
    composition: Composition,
    position: Duration,
  ): TestFrame = jvmExportFrame(composition, position)

  override val minPsnrDb: Double get() = ENCODED_MIN_PSNR_DB

  override val minSsim: Double get() = ENCODED_MIN_SSIM

  private companion object {
    const val DIM = 0.4f
    const val BRIGHT = 1.4f
  }
}
