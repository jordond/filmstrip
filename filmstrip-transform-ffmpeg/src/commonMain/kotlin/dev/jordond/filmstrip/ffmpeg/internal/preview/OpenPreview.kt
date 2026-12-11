package dev.jordond.filmstrip.ffmpeg.internal.preview

import dev.jordond.filmstrip.InternalFilmstripApi
import dev.jordond.filmstrip.diagnostics.DiagnosticEvent
import dev.jordond.filmstrip.diagnostics.report
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.ffmpeg.internal.FfmpegExportEngine
import dev.jordond.filmstrip.ffmpeg.internal.invocationDetails
import dev.jordond.filmstrip.ffmpeg.internal.lowering.PREVIEW_SINK
import dev.jordond.filmstrip.ffmpeg.internal.lowering.PreviewFrames
import dev.jordond.filmstrip.ffmpeg.internal.lowering.PreviewPixels
import dev.jordond.filmstrip.ffmpeg.internal.lowering.previewArguments
import dev.jordond.filmstrip.ffmpeg.internal.lowering.previewFrameBytes
import dev.jordond.filmstrip.ffmpeg.internal.lowering.previewFrames
import dev.jordond.filmstrip.ffmpeg.internal.lowering.previewLanding
import dev.jordond.filmstrip.ffmpeg.internal.lowering.previewSeek
import dev.jordond.filmstrip.ffmpeg.internal.lowering.readingGraphFrom
import dev.jordond.filmstrip.ffmpeg.internal.process.MotionRun
import dev.jordond.filmstrip.ffmpeg.internal.process.ResolvedInput
import dev.jordond.filmstrip.ffmpeg.internal.process.Scratch
import dev.jordond.filmstrip.ffmpeg.internal.process.ToolchainResult
import dev.jordond.filmstrip.ffmpeg.internal.process.chooseForm
import dev.jordond.filmstrip.ffmpeg.internal.process.motionFeeds
import dev.jordond.filmstrip.ffmpeg.internal.process.motionRuns
import dev.jordond.filmstrip.ffmpeg.internal.process.resolve
import dev.jordond.filmstrip.ffmpeg.internal.process.scratchFailure
import dev.jordond.filmstrip.ffmpeg.internal.process.unspawnablePump
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.internal.period
import dev.jordond.filmstrip.transform.internal.refusal
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedHdr
import kotlinx.coroutines.withContext
import kotlinx.io.IOException
import kotlin.time.Duration

/**
 * Spawns the preview pump for [composition], windowed at [at].
 *
 * The process runs the graph [FfmpegExportEngine.export] would run, out of the same lowering, and differs from it
 * only in where it starts and where the frames go. A caller presenting the frames is therefore showing what an export
 * of the same edit writes rather than an approximation of it.
 *
 * ffmpeg settles a seek as it starts, so this is the whole of seeking on this backend: a caller that needs a different
 * position opens another stream and closes the one it holds.
 *
 * @param composition The edit to preview.
 * @param spec What the export would be asked for.
 * @param layoutSize The output frame text is laid out against, as [FfmpegExportEngine.resolve] takes it.
 * @param at Where in the composition the first frame comes from, which the pump opens on the output slot it lands on.
 * A composition whose timeline an input seek cannot window opens at zero instead. Either way
 * [PreviewStream.startPosition] reports where it opened.
 * @param grade The grade to lower at, for a preview rendering the grade of an export it is not lowering. Null settles
 * it from [spec].
 * @param audio Whether the stream carries the edit's audio as [PreviewStream.audio]. An edit with no audio, or one that
 * an export would copy, has none either way.
 * @return The running stream of packed RGBA frames, or why the edit cannot be previewed here.
 */
@InternalFilmstripApi
public suspend fun FfmpegExportEngine.openPreview(
  composition: Composition,
  spec: ExportSpec,
  layoutSize: Size? = null,
  at: Duration = Duration.ZERO,
  grade: ResolvedHdr? = null,
  audio: Boolean = false,
): PreviewStreamResult = spawnPreview(composition, spec, layoutSize, at, grade, PreviewPixels.Rgba, audio)

/**
 * Whether the ffmpeg this engine runs can hand a preview's audio to the caller.
 *
 * Audio leaves the process over a Unix domain socket, so a build without that input protocol, or a machine that
 * cannot bind one, returns false and [openPreview] opens no audio on it either.
 *
 * @return True when an [openPreview] call with `audio = true` can carry sound, false with no toolchain or one without
 * the protocol.
 */
@InternalFilmstripApi
public suspend fun FfmpegExportEngine.hasPreviewAudio(): Boolean =
  (runtime.toolchain() as? ToolchainResult.Available)?.toolchain?.offersPreviewAudio(PreviewAudioFeed::canBind) == true

/**
 * Spawns the preview pump the way [openPreview] does, with frames that come off the pipe as the ten-bit codes the
 * export encodes.
 *
 * Each frame is planar luma, Cb and Cr at full chroma resolution, two little endian bytes a sample, for a read of a
 * kept HDR grade.
 *
 * @return The running stream, or why the edit cannot be previewed here.
 */
@InternalFilmstripApi
public suspend fun FfmpegExportEngine.openPreviewCodes(
  composition: Composition,
  spec: ExportSpec,
  layoutSize: Size?,
  at: Duration,
  grade: ResolvedHdr?,
): PreviewStreamResult = spawnPreview(composition, spec, layoutSize, at, grade, PreviewPixels.TenBitCodes, false)

private suspend fun FfmpegExportEngine.spawnPreview(
  composition: Composition,
  spec: ExportSpec,
  layoutSize: Size?,
  at: Duration,
  grade: ResolvedHdr?,
  pixels: PreviewPixels,
  audio: Boolean,
): PreviewStreamResult {
  val lowered = withContext(PreviewAt(at)) { runs.lowered(composition, spec, layoutSize, grade) }
  val (toolchain, planned) = lowered.graph ?: return PreviewStreamResult.Refused(lowered.export.refusal())

  val scratch =
    try {
      Scratch.create(scratchRoot)
    } catch (failure: IOException) {
      return PreviewStreamResult.Refused(scratchFailure(failure))
    }
  val chosen = chooseForm(planned, planned.previewSeek(at), runtime.bindFeeds)
  val invocation = chosen.invocation
  val motion =
    try {
      invocation.motionFeeds(scratch) { count -> runtime.bindMotion(toolchain, count) }
    } catch (failure: IOException) {
      chosen.feeds?.close()
      scratch.delete()
      return PreviewStreamResult.Refused(scratchFailure(failure))
    }
  val feed =
    if (audio && !invocation.copy && invocation.audioLabel != null &&
      toolchain.carriesPreviewAudio()
    ) {
      PreviewAudioFeed.bind()
    } else {
      null
    }
  val (split, inputs, command, spawned, moving) =
    try {
      val resolvedInputs = invocation.inputs.map { scratch.resolve(it.source, chosen.feeds, motion) }
      val resolvedSidecars = invocation.sidecars.map { scratch.write(it) }

      val split = invocation.previewFrames(at)
      val command =
        invocation.previewArguments(
          toolchain,
          runtime.config,
          resolvedInputs.map { it.path },
          resolvedSidecars,
          at,
          split,
          pixels,
          feed?.url,
        )
      val moving = motion?.let { invocation.motionRuns(toolchain, scratch, resolvedInputs, at) }.orEmpty()
      PreviewCommand(split, resolvedInputs, command, command.readingGraphFrom(scratch), moving)
    } catch (failure: IOException) {
      chosen.feeds?.close()
      motion?.close()
      feed?.close()
      scratch.delete()
      return PreviewStreamResult.Refused(scratchFailure(failure))
    } catch (throwable: Throwable) {
      chosen.feeds?.close()
      motion?.close()
      feed?.close()
      scratch.delete()
      throw throwable
    }
  components.report(
    FfmpegExportEngine.BACKEND,
    DiagnosticEvent.PREVIEW,
    invocationDetails(command, chosen.fallback),
  )

  val frames =
    try {
      chosen.feeds?.start()
      motion?.start(moving, invocation.previewLanding(at))
      runtime.frames(spawned, motion?.secret)
    } catch (failure: IOException) {
      chosen.feeds?.close()
      motion?.close()
      feed?.close()
      scratch.delete()
      return PreviewStreamResult.Refused(unspawnablePump(failure))
    } catch (throwable: Throwable) {
      chosen.feeds?.close()
      motion?.close()
      feed?.close()
      scratch.delete()
      throw throwable
    }

  return PreviewStreamResult.Opened(
    FfmpegPreviewStream(
      frames = frames,
      scratch = scratch,
      size = invocation.output.size,
      startPosition = invocation.previewLanding(at),
      inputs = inputs,
      sink = PREVIEW_SINK,
      frameBytes = invocation.previewFrameBytes(pixels),
      split = split,
      feeds = chosen.feeds,
      motion = motion,
      period = invocation.output.frameRate.period,
      audio = feed,
    ),
  )
}

private data class PreviewCommand(
  val split: PreviewFrames,
  val inputs: List<ResolvedInput>,
  val command: List<String>,
  val spawned: List<String>,
  val moving: List<MotionRun>,
)
