package dev.jordond.filmstrip.player

import dev.jordond.filmstrip.Filmstrip
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.player.contract.ClipParityBackend
import dev.jordond.filmstrip.player.contract.ClipSpeedParityContractTest
import dev.jordond.filmstrip.player.internal.BrowserPlayerEngine
import dev.jordond.filmstrip.player.internal.BrowserPreviewPlanner
import dev.jordond.filmstrip.test.TestFrame
import kotlinx.coroutines.CoroutineScope
import kotlin.time.Duration

class WebClipSpeedParityMediaTest : ClipSpeedParityContractTest(WebClipParity)

internal object WebClipParity : ClipParityBackend {
  private val written = mutableMapOf<Composition, WebExport>()

  override val filmstrip: Filmstrip = CONTRACT_FILMSTRIP

  override val fixtureClip: MediaSource = webFixtureComposition().clips.first().source

  override val frameRate: FrameRate = FrameRate.of(FIXTURE_FRAME_RATE)

  override val minPsnrDb: Double get() = CAPTION_MIN_PSNR_DB

  override val minSsim: Double get() = encodedMinSsim()

  override fun createEngine(scope: CoroutineScope): PlayerEngine =
    BrowserPlayerEngine(
      parent = scope,
      planner = BrowserPreviewPlanner(CONTRACT_COMPONENTS),
      config = PlayerConfig(),
      keyReadDeadline = LOGIC_KEY_READ_DEADLINE,
    )

  override suspend fun movingSource(): MediaSource = fixtureClip

  override suspend fun exportedSource(composition: Composition): MediaSource =
    MediaSource.Uri(exportOf(composition).url)

  override suspend fun exportFrame(
    composition: Composition,
    position: Duration,
  ): TestFrame = webFileFrame(exportOf(composition), position)

  suspend fun exportOf(composition: Composition): WebExport = written.getOrPut(composition) { webExported(composition) }

  private const val CAPTION_MIN_PSNR_DB = 35.5
}
