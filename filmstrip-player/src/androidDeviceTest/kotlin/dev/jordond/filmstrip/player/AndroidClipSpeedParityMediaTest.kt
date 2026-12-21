package dev.jordond.filmstrip.player

import dev.jordond.filmstrip.Filmstrip
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.media3.media3Backend
import dev.jordond.filmstrip.player.contract.ClipParityBackend
import dev.jordond.filmstrip.player.contract.ClipSpeedParityContractTest
import dev.jordond.filmstrip.player.internal.Media3PlayerEngine
import dev.jordond.filmstrip.player.internal.Media3PreviewPlanner
import dev.jordond.filmstrip.test.TestFrame
import kotlinx.coroutines.CoroutineScope
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

class AndroidClipSpeedParityMediaTest : ClipSpeedParityContractTest(AndroidClipParity)

internal object AndroidClipParity : ClipParityBackend {
  override val filmstrip: Filmstrip = contractFilmstrip { media3Backend() }

  override val fixtureClip: MediaSource = androidFixtureClip()

  override val frameRate: FrameRate = FrameRate.of(FIXTURE_FRAME_RATE)

  override val minSsim: Double
    get() = if (exportVideoEncoder == OMX_ENCODER) OMX_ENCODED_MIN_SSIM else ENCODED_MIN_SSIM

  override fun minSsimAt(slot: Long): Double = encodedMinSsimAt(slot, minSsim)

  override val minSsimAfterSolid: Double get() = minOf(minSsim, AFTER_SOLID_MIN_SSIM)

  override val previewReadSlack: Duration get() = 1.milliseconds

  override fun comparedPart(frame: TestFrame): TestFrame = frame.bt709Luma()

  override fun createEngine(scope: CoroutineScope): PlayerEngine =
    Media3PlayerEngine(
      parent = scope,
      context = contractContext(),
      planner = Media3PreviewPlanner(CONTRACT_COMPONENTS, routes = contractRoutes()),
      config = PlayerConfig(),
      keyReadDeadline = LOGIC_KEY_READ_DEADLINE,
    )

  override suspend fun exportedSource(composition: Composition): MediaSource =
    MediaSource.ofPath(androidExportedFile(composition).path)

  override suspend fun exportFrame(
    composition: Composition,
    position: Duration,
  ): TestFrame = androidExportFrameCovering(composition, position)

  private const val OMX_ENCODED_MIN_SSIM = 0.98
  private const val AFTER_SOLID_MIN_SSIM = 0.92
}
