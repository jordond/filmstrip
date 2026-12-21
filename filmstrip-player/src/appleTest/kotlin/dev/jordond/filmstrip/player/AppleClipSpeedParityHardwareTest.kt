package dev.jordond.filmstrip.player

import dev.jordond.filmstrip.Filmstrip
import dev.jordond.filmstrip.avfoundation.avFoundationBackend
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.export.ExportStatus
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media.MediaSink
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.player.contract.ClipParityBackend
import dev.jordond.filmstrip.player.contract.ClipSpeedParityContractTest
import dev.jordond.filmstrip.player.internal.AvPlayerEngine
import dev.jordond.filmstrip.player.internal.AvPreviewPlanner
import dev.jordond.filmstrip.test.TestFrame
import dev.jordond.filmstrip.test.TestScratch
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.withContext
import platform.Foundation.NSUUID
import kotlin.test.fail
import kotlin.time.Duration

class AppleClipSpeedParityHardwareTest : ClipSpeedParityContractTest(AppleClipParity) {
  init {
    pumpMainRunLoopDuringContracts()
  }
}

internal object AppleClipParity : ClipParityBackend {
  private val written = mutableMapOf<Composition, String>()

  override val filmstrip: Filmstrip = Filmstrip { avFoundationBackend() }

  override val fixtureClip: MediaSource = MediaSource.ofPath(appleFixtureClip())

  override val frameRate: FrameRate = FrameRate.of(FIXTURE_FRAME_RATE)

  override fun createEngine(scope: CoroutineScope): PlayerEngine =
    AvPlayerEngine(
      parent = scope,
      planner = AvPreviewPlanner(CONTRACT_COMPONENTS),
      config = PlayerConfig(),
      muted = true,
      keyReadDeadline = LOGIC_KEY_READ_DEADLINE,
    )

  override suspend fun exportedSource(composition: Composition): MediaSource =
    MediaSource.ofPath(writtenPath(composition))

  suspend fun writtenPath(composition: Composition): String =
    written.getOrPut(composition) { export(composition, ExportSpec()) }

  override suspend fun exportFrame(
    composition: Composition,
    position: Duration,
  ): TestFrame = appleFixtureExportFrame(composition, position)

  suspend fun export(
    composition: Composition,
    spec: ExportSpec,
  ): String =
    withContext(Dispatchers.Default) {
      val path = TestScratch.directory + "filmstrip-apple-speed-parity-" + NSUUID().UUIDString + ".mp4"
      val statuses = filmstrip.export(composition, spec, MediaSink.ofPath(path)).toList()
      val finished = statuses.last()
      if (finished is ExportStatus.Failure) fail("the export failed: ${finished.error.message}")
      path
    }
}
