package dev.jordond.filmstrip.player

import dev.jordond.filmstrip.ComponentRegistry
import dev.jordond.filmstrip.Filmstrip
import dev.jordond.filmstrip.edit.Clip
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.edit.Track
import dev.jordond.filmstrip.effect.EffectSpec
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.export.ExportStatus
import dev.jordond.filmstrip.export.Verdict
import dev.jordond.filmstrip.export.VideoRate
import dev.jordond.filmstrip.ffmpeg.ffmpegBackend
import dev.jordond.filmstrip.ffmpeg.ffmpegExportEngine
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.internal.period
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media.MediaSink
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.test.PREVIEW_PARITY_EXPORT_BITRATE
import dev.jordond.filmstrip.test.TestFrame
import kotlinx.coroutines.flow.toList
import java.io.File
import kotlin.test.fail
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.DurationUnit

internal fun jvmFixtureClip(): String = jvmFixture(CLIP_NAME)

internal fun jvmFixture(name: String): String {
  val directory =
    System
      .getProperty(
        FIXTURES,
      ).orEmpty()
      .ifBlank { fail("$FIXTURES was not set. The jvmTest task is what provides it.") }
  val path = File(directory, name)
  if (!path.isFile) fail("The fixture $path was not downloaded.")
  return path.absolutePath
}

internal fun jvmFixtureComposition(effects: List<EffectSpec> = emptyList()): Composition =
  Composition(
    tracks =
      listOf(
        Track(listOf(Clip(MediaSource.ofPath(jvmFixtureClip()), TimeRange.of(Duration.ZERO, CLIP_LENGTH)))),
      ),
    effects = effects,
  )

internal fun jvmFixtureBytesComposition(): Composition =
  Composition(
    tracks =
      listOf(
        Track(
          listOf(
            Clip(MediaSource.ofBytes(File(jvmFixtureClip()).readBytes()), TimeRange.of(Duration.ZERO, CLIP_LENGTH)),
          ),
        ),
      ),
  )

internal fun jvmTwoClipComposition(length: Duration = CLIP_LENGTH): Composition {
  val source = MediaSource.ofPath(jvmFixtureClip())
  val half = length / 2
  return Composition(
    tracks =
      listOf(
        Track(listOf(Clip(source, TimeRange.of(Duration.ZERO, half)), Clip(source, TimeRange.of(half, length)))),
      ),
  )
}

internal fun jvmTrimmedComposition(length: Duration): Composition =
  Composition(
    tracks = listOf(Track(listOf(Clip(MediaSource.ofPath(jvmFixtureClip()), TimeRange.of(Duration.ZERO, length))))),
  )

internal suspend fun jvmExportFrame(
  composition: Composition,
  position: Duration,
): TestFrame = exported(composition).let { decodeFrame(it.path, position, it.size) }

internal suspend fun jvmExportedFile(composition: Composition): String = exported(composition).path

private suspend fun exported(composition: Composition): ExportedFile =
  exports.getOrPut(composition) { exportOf(composition) }

private class ExportedFile(
  val path: String,
  val size: Size,
)

private suspend fun exportOf(composition: Composition): ExportedFile {
  val engine = ffmpegExportEngine(CONTRACT_COMPONENTS)
  val plan =
    when (
      val verdict =
        engine.plan(
          composition,
          ExportSpec(videoRate = VideoRate.Fixed(PREVIEW_PARITY_EXPORT_BITRATE)),
        )
    ) {
      is Verdict.Capable -> verdict.plan
      is Verdict.Degraded -> verdict.plan
      is Verdict.Incapable -> fail("the export refused the fixture: ${verdict.reasons.first().message}")
    }

  val output = File.createTempFile("filmstrip-jvm-export", ".mp4").also { it.deleteOnExit() }
  val finished = engine.export(plan, MediaSink.ofPath(output.absolutePath)).toList().last()
  if (finished is ExportStatus.Failure) fail("the export failed: ${finished.error.message}")
  return ExportedFile(output.absolutePath, plan.output.size)
}

private fun decodeFrame(
  path: String,
  at: Duration,
  size: Size,
): TestFrame {
  val process =
    ProcessBuilder(
      listOf(
        hostFfmpeg,
        "-hide_banner",
        "-loglevel",
        "error",
        "-nostdin",
        "-ss",
        at.toDouble(DurationUnit.SECONDS).toString(),
        "-i",
        path,
        "-frames:v",
        "1",
        "-f",
        "rawvideo",
        "-pix_fmt",
        "rgba",
        "pipe:1",
      ),
    ).start()

  val pixels = process.inputStream.readAllBytes()
  val stderr = process.errorStream.readAllBytes().decodeToString()
  if (process.waitFor() != 0) fail("decoding $path at $at failed: $stderr")
  if (pixels.size != size.width * size.height * CHANNELS) {
    fail("decoding $path at $at gave ${pixels.size} bytes, not a ${size.width}x${size.height} frame")
  }
  return TestFrame(pixels, size)
}

private val exports = mutableMapOf<Composition, ExportedFile>()

private const val FIXTURES = "filmstrip.fixtures"
private const val CLIP_NAME = "apple_export_a.mp4"
private const val CHANNELS = 4

internal val CLIP_LENGTH: Duration = 1500.milliseconds

internal val FIXTURE_FRAME: Size = Size(640, 360)

internal val PROBE_POSITIONS: List<Duration> = listOf(300.milliseconds, 900.milliseconds)

internal const val ENCODED_MIN_PSNR_DB: Double = 42.0

internal const val ENCODED_MIN_SSIM: Double = 0.985

internal val FIXTURE_RATE: FrameRate = FrameRate.of(30)

internal val FIXTURE_FRAME_STEP: Duration = FIXTURE_RATE.period

internal val FIXTURE_SYNC_INTERVAL: Duration = 1.seconds

internal val MID_GOP_POSITION: Duration = 700.milliseconds

internal val CONTRACT_COMPONENTS: ComponentRegistry = Filmstrip { ffmpegBackend() }.components()

internal fun runningPumps(): List<ProcessHandle> =
  ProcessHandle
    .current()
    .descendants()
    .filter {
      it
        .info()
        .command()
        .orElse("")
        .contains("ffmpeg")
    }.toList()

internal fun runningFramePumps(): List<ProcessHandle> =
  runningPumps().filter { handle ->
    handle
      .info()
      .arguments()
      .map { arguments -> arguments.any { it.endsWith(CLIP_NAME) } }
      .orElse(false)
  }
