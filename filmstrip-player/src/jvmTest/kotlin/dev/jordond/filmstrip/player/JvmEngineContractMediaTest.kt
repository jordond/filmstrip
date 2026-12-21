package dev.jordond.filmstrip.player

import dev.jordond.filmstrip.edit.Clip
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.edit.Track
import dev.jordond.filmstrip.ffmpeg.internal.preview.PreviewStreamResult
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.player.contract.EngineUnderTest
import dev.jordond.filmstrip.player.contract.FailingItem
import dev.jordond.filmstrip.player.contract.PlayerEngineContractTest
import dev.jordond.filmstrip.player.internal.FfmpegPlayerEngine
import dev.jordond.filmstrip.player.internal.FfmpegPreviewPlanner
import dev.jordond.filmstrip.player.internal.PreviewPlan
import kotlinx.coroutines.CoroutineScope
import java.io.File
import kotlin.time.Duration

class JvmEngineContractMediaTest : PlayerEngineContractTest() {
  override fun createEngine(scope: CoroutineScope): EngineUnderTest = JvmEngineUnderTest(scope)

  override fun createFailingItem(scope: CoroutineScope): FailingItem {
    val source = File.createTempFile("filmstrip-vanishing", ".mp4").also { it.deleteOnExit() }
    val clip = File(jvmFixtureClip())
    clip.copyTo(source, overwrite = true)
    return FailingItem(
      subject = JvmEngineUnderTest(scope, VanishingSourcePlanner(source)),
      composition = compositionOf(source),
      restoreSource = { clip.copyTo(source, overwrite = true) },
    )
  }

  override val fixture: Composition = jvmFixtureComposition()

  override val bytesFixture: Composition = jvmFixtureBytesComposition()

  override val claimsLiveParameterRedraw: Boolean = false

  override val fixtureFrameRate: FrameRate = FIXTURE_RATE
}

internal class JvmEngineUnderTest(
  scope: CoroutineScope,
  planner: FfmpegPreviewPlanner = FfmpegPreviewPlanner(CONTRACT_COMPONENTS),
) : EngineUnderTest {
  override val engine: FfmpegPlayerEngine =
    FfmpegPlayerEngine(
      parent = scope,
      planner = planner,
      config = PlayerConfig(),
      audio = null,
    )

  override val platformLoads: Int get() = engine.platformLoads

  override val reportsPlatformDuration: Boolean = false

  override val platformDuration: Duration? = null

  override suspend fun awaitQuiet() {
    engine.awaitQuiet()
  }

  override suspend fun shownAt(): Duration? = engine.presentedAt

  override val namesPictureShown: Boolean get() = true
}

private class VanishingSourcePlanner(
  private val source: File,
) : FfmpegPreviewPlanner(CONTRACT_COMPONENTS) {
  private var vanished = false

  override suspend fun open(
    plan: PreviewPlan,
    composition: Composition,
    at: Duration,
  ): PreviewStreamResult {
    if (!vanished) source.delete()
    vanished = true
    return super.open(plan, composition, at)
  }
}

private fun compositionOf(source: File): Composition =
  Composition(
    tracks =
      listOf(
        Track(listOf(Clip(MediaSource.ofPath(source.absolutePath), TimeRange.of(Duration.ZERO, CLIP_LENGTH)))),
      ),
  )
