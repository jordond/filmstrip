package dev.jordond.filmstrip.ffmpeg.still

import dev.jordond.filmstrip.FilmstripError
import dev.jordond.filmstrip.ffmpeg.FfmpegConfig
import dev.jordond.filmstrip.ffmpeg.internal.FfmpegRuntime
import dev.jordond.filmstrip.ffmpeg.internal.process.PACKET_DROP_FILTER
import dev.jordond.filmstrip.ffmpeg.internal.process.ProcessRunner
import dev.jordond.filmstrip.ffmpeg.internal.still.FfmpegStillEncoder
import dev.jordond.filmstrip.ffmpeg.internal.still.STILL_ENCODE_WINDOW
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.still.WebpBytes
import io.kotest.matchers.collections.shouldContainInOrder
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.io.files.Path
import java.io.File
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class FfmpegStillEncoderTest {
  private val directory = Files.createTempDirectory("filmstrip-still-encoder").toFile()
  private val scratch = File(directory, "scratch").apply { mkdirs() }
  private val argsLog = File(directory, "args.log")
  private val started = File(directory, "started")
  private val picture = ByteArray(SIZE.width * SIZE.height * 4)
  private var window: Duration? = null

  @AfterTest
  fun clean() {
    directory.deleteRecursively()
  }

  @Test
  fun `an ffmpeg without libwebp is unavailable by name and nothing is spawned`() =
    runBlocking<Unit> {
      val encoder = encoderOf(ffmpeg(libwebp = false, encode = WRITES))

      val answer = encoder.webp(picture, SIZE, QUALITY).shouldBeInstanceOf<WebpBytes.Unavailable>()

      answer.reason shouldContain "libwebp"
      argsLog.exists() shouldBe false
      scratchFiles() shouldBe emptyList()
    }

  @Test
  fun `the command carries the quality and the size it was given`() =
    runBlocking<Unit> {
      val encoder = encoderOf(ffmpeg(libwebp = true, encode = WRITES))

      val answer = encoder.webp(picture, SIZE, QUALITY).shouldBeInstanceOf<WebpBytes.Written>()

      answer.bytes.decodeToString() shouldBe WEBP_MARKER
      val arguments = argsLog.readLines()
      arguments.shouldContainInOrder("-quality", QUALITY.toString())
      arguments.shouldContainInOrder("-s", "${SIZE.width}x${SIZE.height}")
      arguments.shouldContainInOrder("-c:v", "libwebp")
      scratchFiles() shouldBe emptyList()
    }

  @Test
  fun `the files live in a fresh private directory that is gone afterwards`() =
    runBlocking<Unit> {
      val encoder = encoderOf(ffmpeg(libwebp = true, encode = WRITES))

      encoder.webp(picture, SIZE, QUALITY).shouldBeInstanceOf<WebpBytes.Written>()

      val arguments = argsLog.readLines()
      val input = File(arguments[arguments.indexOf("-i") + 1])
      val output = File(arguments.last())
      input.parentFile shouldBe output.parentFile
      input.parentFile.parentFile shouldBe scratch
      input.parentFile.exists() shouldBe false
    }

  @Test
  fun `the wait is the probe deadline for the still window`() =
    runBlocking<Unit> {
      val encoder = encoderOf(ffmpeg(libwebp = true, encode = WRITES))

      encoder.webp(picture, SIZE, QUALITY)

      window shouldBe STILL_ENCODE_WINDOW
    }

  @Test
  fun `an ffmpeg that cannot be started is a failure naming it`() =
    runBlocking<Unit> {
      val script = ffmpeg(libwebp = true, encode = WRITES)
      val encoder = encoderOf(script)
      encoder.webp(picture, SIZE, QUALITY).shouldBeInstanceOf<WebpBytes.Written>()
      script.delete()

      val failed = encoder.webp(picture, SIZE, QUALITY).failureMessage()

      failed shouldContain "could not be started"
      scratchFiles() shouldBe emptyList()
    }

  @Test
  fun `an ffmpeg past its deadline is a failure naming the timeout`() =
    runBlocking<Unit> {
      val encoder = encoderOf(ffmpeg(libwebp = true, encode = HANGS), DEADLINE)

      val failed = encoder.webp(picture, SIZE, QUALITY).failureMessage()

      failed shouldContain "still encoding"
      failed shouldContain "$DEADLINE"
      scratchFiles() shouldBe emptyList()
    }

  @Test
  fun `a non zero exit is a failure carrying the stderr tail`() =
    runBlocking<Unit> {
      val encoder = encoderOf(ffmpeg(libwebp = true, encode = "echo 'bad pixels' >&2; exit 3"))

      val failed = encoder.webp(picture, SIZE, QUALITY).failureMessage()

      failed shouldContain "exited with 3"
      failed shouldContain "bad pixels"
      scratchFiles() shouldBe emptyList()
    }

  @Test
  fun `an empty output is a failure naming it`() =
    runBlocking<Unit> {
      val encoder = encoderOf(ffmpeg(libwebp = true, encode = ": > \"\$last\""))

      encoder.webp(picture, SIZE, QUALITY).failureMessage() shouldContain "empty"
      scratchFiles() shouldBe emptyList()
    }

  @Test
  fun `no output file is a failure naming it`() =
    runBlocking<Unit> {
      val encoder = encoderOf(ffmpeg(libwebp = true, encode = ":"))

      encoder.webp(picture, SIZE, QUALITY).failureMessage() shouldContain "no file"
      scratchFiles() shouldBe emptyList()
    }

  @Test
  fun `a cancelled encode leaves no file behind`() =
    runBlocking<Unit> {
      val encoder = encoderOf(ffmpeg(libwebp = true, encode = "touch '${started.path}'; $HANGS"))

      val job = launch(Dispatchers.Default) { encoder.webp(picture, SIZE, QUALITY) }
      withTimeout(WAIT) { while (!started.exists()) delay(POLL) }
      job.cancelAndJoin()

      scratchFiles() shouldBe emptyList()
    }

  @Test
  fun `a scratch root that cannot hold a directory is a failure and not a throw`() =
    runBlocking<Unit> {
      val blocked = File(directory, "blocked").apply { writeText("a file where the root should be") }
      val encoder = encoderOf(ffmpeg(libwebp = true, encode = WRITES), root = blocked)

      encoder.webp(picture, SIZE, QUALITY).failureMessage() shouldContain "could not read or write"
    }

  private fun WebpBytes.failureMessage(): String =
    shouldBeInstanceOf<WebpBytes.Failed>().error.shouldBeInstanceOf<FilmstripError.Underlying>().message

  private fun scratchFiles(): List<String> = scratch.list().orEmpty().toList()

  private fun encoderOf(
    ffmpeg: File,
    deadline: Duration = WAIT,
    root: File = scratch,
  ): FfmpegStillEncoder {
    val runtime =
      FfmpegRuntime.unshared(
        FfmpegConfig(executablePath = ffmpeg.path, probePath = script("ffprobe", "exit 1").path),
        deadline = {
          if (it == STILL_ENCODE_WINDOW) window = it
          deadline
        },
        runner = ProcessRunner(GRACE),
      )
    return FfmpegStillEncoder(runtime, Path(root.path))
  }

  private fun ffmpeg(
    libwebp: Boolean,
    encode: String,
  ): File {
    val webp = if (libwebp) "' V....D libwebp WebP'" else ""
    return script(
      "ffmpeg",
      "case \"\$*\" in " +
        "*-bsfs*) printf '%s\\n' 'Bitstream filters:' '$PACKET_DROP_FILTER' ;; " +
        "*-encoders*) printf '%s\\n' 'Encoders:' ' ------' ' V....D libx264 H.264' $webp ;; " +
        "*-version*) printf '%s\\n' 'ffmpeg version 8.0.1 Copyright (c) 2000-2025 the FFmpeg developers' ;; " +
        "*-frames:v*) printf '%s\\n' \"\$@\" > '${argsLog.path}'; for last; do :; done; $encode ;; esac",
    )
  }

  private fun script(
    name: String,
    body: String,
  ): File =
    File(directory, name).apply {
      writeText("#!/bin/sh\n$body\n")
      setExecutable(true)
    }

  private companion object {
    val SIZE = Size(8, 4)
    const val QUALITY = 37
    const val WEBP_MARKER = "RIFFwebp"
    const val WRITES = "printf RIFFwebp > \"\$last\""
    const val HANGS = "exec sleep 30"
    val DEADLINE = 300.milliseconds
    val GRACE = 200.milliseconds
    val WAIT = 20.seconds
    val POLL = 20.milliseconds
  }
}
