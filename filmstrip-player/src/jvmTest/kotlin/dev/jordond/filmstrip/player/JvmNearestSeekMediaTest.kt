package dev.jordond.filmstrip.player

import dev.jordond.filmstrip.Filmstrip
import dev.jordond.filmstrip.diagnostics.DiagnosticEvent
import dev.jordond.filmstrip.diagnostics.DiagnosticEvent.Detail
import dev.jordond.filmstrip.edit.Clip
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.edit.Track
import dev.jordond.filmstrip.edit.outputSlotTime
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.ffmpeg.ffmpegBackend
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.player.contract.awaitComposition
import dev.jordond.filmstrip.player.contract.awaitContract
import dev.jordond.filmstrip.player.contract.awaitFrame
import dev.jordond.filmstrip.player.contract.contractTest
import dev.jordond.filmstrip.player.contract.withEngine
import dev.jordond.filmstrip.player.internal.FfmpegPreviewPlanner
import dev.jordond.filmstrip.player.internal.PlanResult
import dev.jordond.filmstrip.player.internal.frameRate
import dev.jordond.filmstrip.player.internal.nearestSeekLanding
import dev.jordond.filmstrip.transform.internal.KeyAsk
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import java.io.File
import kotlin.math.absoluteValue
import kotlin.test.Test
import kotlin.test.fail
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class JvmNearestSeekMediaTest {
  private val events = mutableListOf<DiagnosticEvent>()
  private val components =
    Filmstrip {
      ffmpegBackend()
      addDiagnosticListener { event -> synchronized(events) { events += event } }
    }.components()

  @Test
  fun `the contract fixture lands on its second sync sample`() = landsOnKeys(jvmFixtureComposition())

  @Test
  fun `an NTSC clip lands on its second sync sample`() =
    landsOnKeys(clipComposition(checkNotNull(madeClip(NTSC_ARGUMENTS))))

  @Test
  fun `an open GOP clip lands on its second sync sample`() {
    val clip = madeClip(OPEN_GOP_ARGUMENTS) ?: return
    return landsOnKeys(clipComposition(clip))
  }

  private fun landsOnKeys(composition: Composition) =
    contractTest { scope ->
      val planner = FfmpegPreviewPlanner(components)
      val resolved = planned(planner, composition)
      val rate = resolved.frameRate
      val landings = mutableListOf<Duration>()
      val frames = mutableListOf<ByteArray>()
      val source = (
        composition.tracks
          .first()
          .clips
          .first()
          .source
      )

      val subject = JvmEngineUnderTest(scope, planner)
      withEngine(subject.engine) { recorder ->
        val engine = subject.engine
        engine.awaitComposition(composition).shouldBeInstanceOf<SetCompositionResult.Success>()
        awaitContract("the first frame to land") { recorder.playhead != null }
        TARGETS.forEach { (target, slot) ->
          val before = recorder.seekCompletions.size
          engine.seekTo(target, SeekAccuracy.Nearest)
          awaitContract("the seek to $target to complete") { recorder.seekCompletions.size > before }
          val landed = recorder.seekCompletions.last().position
          val expected = resolved.nearestSeekLanding(target) { s, ask -> planner.syncNeighbours(s, ask) }

          landed shouldBe expected.time
          landed shouldBe outputSlotTime(slot, rate)
          ((landed - target).absoluteValue <= 250.milliseconds) shouldBe true
          startsAtOrAfterKey(planner, source, landed)
          landings += landed
          frames += engine.readback.awaitFrame(landed).pixels
        }
      }

      val exact = JvmEngineUnderTest(scope, planner)
      withEngine(exact.engine) { recorder ->
        val engine = exact.engine
        engine.awaitComposition(composition).shouldBeInstanceOf<SetCompositionResult.Success>()
        awaitContract("the first frame to land") { recorder.playhead != null }
        landings.forEachIndexed { index, landed ->
          val before = recorder.seekCompletions.size
          engine.seekTo(landed, SeekAccuracy.Exact)
          awaitContract("the exact seek to $landed to complete") { recorder.seekCompletions.size > before }
          recorder.seekCompletions.last().position shouldBe landed
          engine.readback
            .awaitFrame(landed)
            .pixels
            .contentEquals(frames[index]) shouldBe true
        }
      }
    }

  private suspend fun startsAtOrAfterKey(
    planner: FfmpegPreviewPlanner,
    source: MediaSource,
    landed: Duration,
  ) {
    val key = planner.syncNeighbours(source, KeyAsk(landed, Duration.ZERO, landed + 1.seconds))?.before ?: Duration.ZERO
    val command = synchronized(events) { events.last { it.name == DiagnosticEvent.PREVIEW } }.detail[Detail.COMMAND]
    val words = command.orEmpty().split(' ')
    val start = words.getOrNull(words.indexOf("-ss") + 1)?.toDoubleOrNull() ?: 0.0
    (start >= key.inWholeMilliseconds / MILLIS - SLACK) shouldBe true
  }

  private fun planned(
    planner: FfmpegPreviewPlanner,
    composition: Composition,
  ) = kotlinx.coroutines.runBlocking {
    when (val result = planner.plan(composition, PlayerConfig().qualityPolicy, ExportSpec())) {
      is PlanResult.Ready -> result.plan.resolved
      is PlanResult.Refused -> fail("the preview refused the composition: ${result.error}")
    }
  }

  private fun clipComposition(clip: File): Composition =
    Composition(
      tracks =
        listOf(
          Track(listOf(Clip(MediaSource.ofPath(clip.absolutePath), TimeRange.of(Duration.ZERO, 3.seconds)))),
        ),
    )

  private fun madeClip(arguments: List<String>): File? {
    val clip = File.createTempFile("filmstrip-nearest", ".mp4").also { it.deleteOnExit() }
    val process =
      ProcessBuilder(listOf(hostFfmpeg, "-hide_banner", "-loglevel", "error", "-y") + arguments + clip.absolutePath)
        .redirectErrorStream(true)
        .start()
    val output = process.inputStream.readAllBytes().decodeToString()
    if (process.waitFor() == 0) return clip
    if (output.contains("libx265")) return null
    fail("making the clip failed: $output")
  }

  private companion object {
    const val MILLIS = 1000.0
    const val SLACK = 0.001
    val TARGETS: List<Pair<Duration, Long>> =
      listOf(1_200.milliseconds to 30L, 800.milliseconds to 30L, 700.milliseconds to 21L)
    val NTSC_ARGUMENTS =
      listOf("-f", "lavfi", "-i", "testsrc2=size=320x180:rate=30000/1001:duration=3", "-c:v", "libx264", "-g", "30") +
        listOf("-keyint_min", "30", "-sc_threshold", "0", "-pix_fmt", "yuv420p")
    val OPEN_GOP_ARGUMENTS =
      listOf(
        "-f",
        "lavfi",
        "-i",
        "testsrc2=size=320x180:rate=30:duration=3",
        "-c:v",
        "libx265",
        "-pix_fmt",
        "yuv420p",
      ) +
        listOf("-x265-params", "keyint=30:min-keyint=30:open-gop=1:bframes=3:scenecut=0:log-level=error")
  }
}
