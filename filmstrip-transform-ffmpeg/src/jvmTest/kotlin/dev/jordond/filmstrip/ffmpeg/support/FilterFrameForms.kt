package dev.jordond.filmstrip.ffmpeg.support

import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.ffmpeg.internal.lowering.PREVIEW_PIXEL_FORMAT
import dev.jordond.filmstrip.ffmpeg.internal.lowering.PreviewPixels
import dev.jordond.filmstrip.ffmpeg.internal.lowering.previewArguments
import dev.jordond.filmstrip.ffmpeg.internal.lowering.previewFrameBytes
import dev.jordond.filmstrip.ffmpeg.internal.lowering.previewSeek
import dev.jordond.filmstrip.ffmpeg.internal.lowering.readingGraphFrom
import dev.jordond.filmstrip.ffmpeg.internal.process.ChosenForm
import dev.jordond.filmstrip.ffmpeg.internal.process.Scratch
import dev.jordond.filmstrip.ffmpeg.internal.process.chooseForm
import io.kotest.assertions.withClue
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import kotlin.time.Duration

internal suspend fun FilterFrames.rawFrames(
  composition: Composition,
  count: Int,
  rewrite: (List<String>) -> List<String> = { it },
): ByteArray {
  val (toolchain, invocation) =
    engine.runs
      .lowered(composition, ExportSpec(), null)
      .graph
      .shouldNotBeNull()
  val scratch = Scratch.create(engine.scratchRoot)
  try {
    val bytes = invocation.previewFrameBytes(PreviewPixels.Rgba) * count
    val read =
      withInputs(invocation, toolchain, scratch, Duration.ZERO) { inputs ->
        val command =
          invocation
            .previewArguments(
              toolchain,
              engine.runtime.config,
              inputs,
              invocation.sidecars.map { scratch.write(it) },
              Duration.ZERO,
            ).let(rewrite)
            .readingGraphFrom(scratch)
        val process = ProcessBuilder(command).redirectError(ProcessBuilder.Redirect.DISCARD).start()
        process.inputStream.readNBytes(bytes).also { process.destroy() }
      }
    read.size shouldBe bytes
    return read
  } finally {
    scratch.delete()
  }
}

internal suspend fun FilterFrames.assertFormsAgree(
  plan: Composition,
  frames: Int,
  at: Duration = Duration.ZERO,
) {
  val drawn = formPlanes(plan, frames, live = false, at = at)
  val planes = formPlanes(plan, frames, live = true, at = at)
  val differing = drawn.indices.count { drawn[it] != planes[it] }
  withClue("$differing of ${drawn.size} samples differ") { differing shouldBe 0 }
  val frameBytes = drawn.size / frames
  drawn.copyOfRange(0, frameBytes).contentEquals(drawn.copyOfRange(drawn.size - frameBytes, drawn.size)) shouldBe false
}

internal suspend fun FilterFrames.formPlanes(
  composition: Composition,
  count: Int,
  live: Boolean,
  at: Duration = Duration.ZERO,
  spec: ExportSpec = ExportSpec(),
  clock: String? = null,
): ByteArray {
  val (toolchain, planned) =
    engine.runs
      .lowered(composition, spec, null)
      .graph
      .shouldNotBeNull()
  val chosen =
    if (live) {
      chooseForm(planned, planned.previewSeek(at), engine.runtime.bindFeeds).also { it.feeds.shouldNotBeNull() }
    } else {
      ChosenForm(planned, null, null)
    }
  val invocation = chosen.invocation
  val scratch = Scratch.create(engine.scratchRoot)
  try {
    val size = invocation.output.size
    val bytes = size.width * size.height * PLANES_BYTES_PER_TWO_PIXELS / 2 * count
    val read =
      withInputs(invocation, toolchain, scratch, at, chosen.feeds) { inputs ->
        val command =
          invocation
            .previewArguments(
              toolchain,
              engine.runtime.config,
              inputs,
              invocation.sidecars.map { scratch.write(it) },
              at,
            ).flatMap { if (it == PREVIEW_PIXEL_FORMAT) PLANES_ARGUMENTS else listOf(it) }
            .also { arguments -> if (clock != null) arguments.any(LOOK_TICK_CLOCK::containsMatchIn) shouldBe true }
            .map { if (clock == null) it else it.replace(LOOK_TICK_CLOCK, clock) }
            .readingGraphFrom(scratch)
        chosen.feeds?.start()
        val process = ProcessBuilder(command).redirectError(ProcessBuilder.Redirect.DISCARD).start()
        process.inputStream.readNBytes(bytes).also { process.destroy() }
      }
    read.size shouldBe bytes
    return read
  } finally {
    chosen.feeds?.close()
    scratch.delete()
  }
}

internal suspend fun FilterFrames.planesAtExactTicks(
  composition: Composition,
  count: Int,
  tick: String,
): ByteArray = formPlanes(composition, count, live = false, clock = tick)

private val LOOK_TICK_CLOCK = Regex("""floor\(\(floor\(T\*[^)]*\)[^)]*\)[^)]*\)""")

internal suspend fun FilterFrames.commandOf(composition: Composition): List<String> {
  val (toolchain, invocation) =
    engine.runs
      .lowered(composition, ExportSpec(), null)
      .graph
      .shouldNotBeNull()
  return invocation.previewArguments(
    toolchain,
    engine.runtime.config,
    invocation.inputs.map { it.source.toString() },
    invocation.sidecars.map { it.extension },
    Duration.ZERO,
  )
}
