package dev.jordond.filmstrip.ffmpeg.internal.still

import dev.jordond.filmstrip.FilmstripError
import dev.jordond.filmstrip.failureDetail
import dev.jordond.filmstrip.ffmpeg.internal.FfmpegRuntime
import dev.jordond.filmstrip.ffmpeg.internal.process.ProcessOutput
import dev.jordond.filmstrip.ffmpeg.internal.process.Scratch
import dev.jordond.filmstrip.ffmpeg.internal.process.Toolchain
import dev.jordond.filmstrip.ffmpeg.internal.process.ToolchainResult
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.still.StillEncoder
import dev.jordond.filmstrip.still.WebpBytes
import kotlinx.coroutines.CancellationException
import kotlinx.io.IOException
import kotlinx.io.buffered
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem
import kotlinx.io.readByteArray
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

internal class FfmpegStillEncoder(
  private val runtime: FfmpegRuntime,
  private val scratchRoot: Path,
) : StillEncoder {
  override suspend fun webp(
    rgba: ByteArray,
    size: Size,
    qualityPercent: Int,
  ): WebpBytes {
    val toolchain =
      when (val result = runtime.toolchain()) {
        is ToolchainResult.Unavailable -> return WebpBytes.Failed(result.error)
        is ToolchainResult.Available -> result.toolchain
      }
    if (!toolchain.hasEncoder(LIBWEBP)) {
      return WebpBytes.Unavailable("The ffmpeg at ${toolchain.ffmpeg}, which has no $LIBWEBP encoder,")
    }

    var scratch: Scratch? = null
    return try {
      val made = Scratch.create(scratchRoot)
      scratch = made
      val input = made.write(rgba, "rgba")
      val output = made.reserve("webp")
      val deadline = runtime.deadline(STILL_ENCODE_WINDOW)
      val run = runtime.capture(commandOf(toolchain, input, output, size, qualityPercent), deadline)
      readOutput(run, Path(output), deadline)
    } catch (cancelled: CancellationException) {
      throw cancelled
    } catch (failed: IOException) {
      failure("ffmpeg could not read or write the still's files: $failed")
    } catch (failed: Exception) {
      failure("ffmpeg could not encode the still: ${failed.failureDetail()}")
    } finally {
      scratch?.delete()
    }
  }

  private fun commandOf(
    toolchain: Toolchain,
    input: String,
    output: String,
    size: Size,
    qualityPercent: Int,
  ): List<String> =
    listOf(
      toolchain.ffmpeg,
      "-v",
      "error",
      "-f",
      "rawvideo",
      "-pix_fmt",
      "rgba",
      "-s",
      "${size.width}x${size.height}",
      "-i",
      input,
      "-frames:v",
      "1",
      "-c:v",
      LIBWEBP,
      "-quality",
      qualityPercent.toString(),
      "-f",
      "webp",
      "-y",
      output,
    )

  private fun readOutput(
    run: ProcessOutput,
    output: Path,
    deadline: Duration,
  ): WebpBytes =
    when {
      !run.started -> {
        failure("ffmpeg could not be started to encode the still.")
      }
      run.timedOut -> {
        failure("ffmpeg was still encoding the still after $deadline.")
      }
      run.exitCode != 0 -> {
        failure("ffmpeg exited with ${run.exitCode} encoding the still: ${run.stderr.takeLast(TAIL)}")
      }
      !SystemFileSystem.exists(output) -> {
        failure("ffmpeg wrote no file for the still.")
      }
      else -> {
        val bytes = SystemFileSystem.source(output).buffered().use { it.readByteArray() }
        if (bytes.isEmpty()) failure("ffmpeg wrote an empty file for the still.") else WebpBytes.Written(bytes)
      }
    }

  private fun failure(message: String): WebpBytes = WebpBytes.Failed(FilmstripError.Underlying(null, message))
}

internal val STILL_ENCODE_WINDOW = 30.seconds

private const val LIBWEBP = "libwebp"
private val TAIL = 400
