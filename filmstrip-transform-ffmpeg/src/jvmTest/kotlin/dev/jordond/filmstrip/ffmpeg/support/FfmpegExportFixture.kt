package dev.jordond.filmstrip.ffmpeg.support

import dev.jordond.filmstrip.CapabilitiesResult
import dev.jordond.filmstrip.Filmstrip
import dev.jordond.filmstrip.color.ArgbColor
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.compositionOf
import dev.jordond.filmstrip.effect.EffectResolver
import dev.jordond.filmstrip.effects.BuiltInEffectResolver
import dev.jordond.filmstrip.effects.color.brightness
import dev.jordond.filmstrip.effects.geometry.crop
import dev.jordond.filmstrip.effects.overlay.ImageOverlay
import dev.jordond.filmstrip.effects.overlay.OverlayAnimation
import dev.jordond.filmstrip.export.AdjustmentKind
import dev.jordond.filmstrip.export.ExportPlan
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.export.ExportStatus
import dev.jordond.filmstrip.export.Verdict
import dev.jordond.filmstrip.ffmpeg.FfmpegConfig
import dev.jordond.filmstrip.ffmpeg.ffmpegBackend
import dev.jordond.filmstrip.ffmpeg.internal.FfmpegPlanner
import dev.jordond.filmstrip.ffmpeg.internal.FfmpegRuntime
import dev.jordond.filmstrip.ffmpeg.internal.LoopedReads
import dev.jordond.filmstrip.ffmpeg.internal.loopedReadsOf
import dev.jordond.filmstrip.ffmpeg.internal.lowering.Invocation
import dev.jordond.filmstrip.ffmpeg.internal.lowering.StillReads
import dev.jordond.filmstrip.ffmpeg.internal.lowering.formatSeconds
import dev.jordond.filmstrip.ffmpeg.internal.picture.stillPicturesOf
import dev.jordond.filmstrip.ffmpeg.internal.process.ProcessRunner
import dev.jordond.filmstrip.ffmpeg.internal.process.ToolchainLocator
import dev.jordond.filmstrip.ffmpeg.internal.process.ToolchainResult
import dev.jordond.filmstrip.ffmpeg.internal.process.readablePath
import dev.jordond.filmstrip.ffmpeg.support.ExportConstants.HALF
import dev.jordond.filmstrip.ffmpeg.support.OverlayConstants.BAR_FILL
import dev.jordond.filmstrip.ffmpeg.support.OverlayConstants.OVERLAY_COLOR
import dev.jordond.filmstrip.ffmpeg.support.OverlayConstants.OVERLAY_SIZE
import dev.jordond.filmstrip.geometry.AspectRatio
import dev.jordond.filmstrip.geometry.Corner
import dev.jordond.filmstrip.geometry.Fill
import dev.jordond.filmstrip.geometry.Fit
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.ImageSource
import dev.jordond.filmstrip.media.MediaInfo
import dev.jordond.filmstrip.media.MediaSink
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.media.ProbeResult
import dev.jordond.filmstrip.transform.internal.LoweredExport
import dev.jordond.filmstrip.transform.internal.copy.CopyPacketRead
import dev.jordond.filmstrip.transform.internal.copy.copyOpenings
import dev.jordond.filmstrip.transform.internal.negotiation.Ask
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedTrack
import io.kotest.assertions.withClue
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.flow.toList
import java.io.File
import kotlin.time.Duration
import kotlin.time.DurationUnit

internal class FfmpegExportFixture {
  internal val fixtures = File(System.getProperty("filmstrip.fixtures").orEmpty())
  internal val landscape = File(fixtures, "export_landscape.mp4")
  internal val portrait = File(fixtures, "export_portrait.mp4")
  internal val long = File(fixtures, "export_long.mp4")
  internal val bed = File(fixtures, "tone_bed_880.mp4")
  internal val hdr = File(fixtures, "export_hdr.mp4")
  internal val hdrHlg = File(fixtures, "export_hdr_hlg.mp4")

  internal val filmstrip = Filmstrip { ffmpegBackend() }

  internal suspend fun plannedRun(
    composition: Composition,
    spec: ExportSpec,
  ): ExportPlan =
    when (val verdict = filmstrip.plan(composition, spec)) {
      is Verdict.Capable -> {
        verdict.plan
      }
      is Verdict.Degraded -> {
        verdict.plan.also {
          val frameOnly =
            verdict.adjustments.isNotEmpty() &&
              verdict.adjustments.all { adjustment -> adjustment.kind == AdjustmentKind.ResolutionClamped }
          withClue("the plan degraded for more than the frame: ${verdict.adjustments.map { it.message }}") {
            frameOnly.shouldBeTrue()
          }
        }
      }
      is Verdict.Incapable -> {
        error("the edit cannot run: ${verdict.reasons}")
      }
    }

  internal suspend fun exported(
    plan: ExportPlan,
    output: File,
  ): MediaInfo {
    val finished = filmstrip.export(plan, MediaSink.ofPath(output.absolutePath)).toList().last()
    if (finished is ExportStatus.Failure) error(finished.error.message)
    return finished.shouldBeInstanceOf<ExportStatus.Success>().info
  }

  internal suspend fun plannedTracks(
    composition: Composition,
    spec: ExportSpec,
    sources: List<MediaSource>,
  ): List<ResolvedTrack> =
    plannedLowering(composition, spec, sources)
      .export.composition
      .shouldNotBeNull()
      .tracks

  internal suspend fun plannedLowering(
    composition: Composition,
    spec: ExportSpec,
    sources: List<MediaSource>,
    resolvers: List<EffectResolver> = listOf(BuiltInEffectResolver()),
  ): LoweredExport<Invocation> {
    val located = ToolchainLocator(FfmpegConfig(), ProcessRunner()).toolchain()
    val toolchain = located.shouldBeInstanceOf<ToolchainResult.Available>().toolchain
    val device = filmstrip.capabilities().shouldBeInstanceOf<CapabilitiesResult.Success>().capabilities
    val infos = sources.associateWith { filmstrip.probe(it).shouldBeInstanceOf<ProbeResult.Success>().info }
    val runtime = FfmpegRuntime.of(FfmpegConfig())
    val openings =
      copyOpenings(composition) { source, cut ->
        runtime.syncSampleAtOrBefore(toolchain, readablePath(source).shouldNotBeNull(), cut).answer()
      }
    val planner = FfmpegPlanner(toolchain, resolvers)
    val ask = Ask(spec, device, infos, openings, undecodable = emptyMap())
    val packets =
      planner.copyPacketWindowOf(composition, ask)?.let { window ->
        runtime
          .copyPackets(toolchain, readablePath(window.source).shouldNotBeNull(), window.from, window.to)
          .shouldBeInstanceOf<CopyPacketRead.Read>()
          .packets
      }
    val settled = Ask(spec, device, infos, openings, copyPackets = packets, undecodable = emptyMap())
    val looped =
      runtime
        .loopedReadsOf(toolchain, planner.loopedAsksOf(composition, settled)) { readablePath(it) }
        .shouldBeInstanceOf<LoopedReads.Read>()
        .bySourceIndex
    val stills =
      stillPicturesOf(toolchain, planner.stillAsksOf(composition, settled))
        .shouldBeInstanceOf<StillReads.Read>()
        .byAsk
    return planner.lower(composition, settled, loopedReads = looped, stills = stills)
  }

  internal fun available(): Boolean = landscape.isFile && portrait.isFile

  internal fun frameAt(
    path: String,
    at: Duration,
  ): ByteArray {
    val process =
      ProcessBuilder(
        hostFfmpeg,
        "-hide_banner",
        "-loglevel",
        "error",
        "-ss",
        formatSeconds(at.toDouble(DurationUnit.SECONDS)),
        "-i",
        path,
        "-frames:v",
        "1",
        "-f",
        "rawvideo",
        "-pix_fmt",
        "rgb24",
        "-",
      ).start()
    val frame = process.inputStream.readBytes()
    process.waitFor()
    withClue("ffmpeg decoded no frame at $at of $path") { frame.isNotEmpty().shouldBeTrue() }
    return frame
  }

  internal suspend fun exportedWatermark(
    name: String,
    overlay: ImageOverlay?,
    clips: Int = 1,
    onClip: Boolean = false,
    spec: ExportSpec = ExportSpec(),
  ): ExportedOverlay {
    val output = File.createTempFile(name, ".mp4").also { it.delete() }
    val composition =
      compositionOf {
        repeat(clips) { index ->
          clip(MediaSource.ofPath(landscape.absolutePath)) {
            if (onClip && index == clips - 1) overlay?.let { mark -> effects { add(mark) } }
          }
        }
        if (!onClip) overlay?.let { mark -> effects { add(mark) } }
      }

    val plan =
      when (val verdict = filmstrip.plan(composition, spec)) {
        is Verdict.Capable -> verdict.plan
        is Verdict.Degraded -> verdict.plan
        is Verdict.Incapable -> error(verdict.reasons.joinToString { it.message })
      }
    val finished = filmstrip.export(plan, MediaSink.ofPath(output.absolutePath)).toList().last()
    if (finished is ExportStatus.Failure) error(finished.error.message)
    finished.shouldBeInstanceOf<ExportStatus.Success>()

    return ExportedOverlay(output, plan)
  }

  internal suspend fun exportedOverFill(
    name: String,
    overlay: ImageOverlay?,
    underFill: Boolean = false,
    lead: Duration = Duration.ZERO,
    fill: ArgbColor = BAR_FILL,
  ): ExportedOverlay {
    val output = File.createTempFile(name, ".mp4").also { it.delete() }
    val composition =
      compositionOf {
        track {
          clip(MediaSource.ofPath(landscape.absolutePath))
          if (lead > Duration.ZERO) start(lead)
        }
        effects {
          crop(AspectRatio.Portrait, fit = Fit.Contain)
          if (underFill) brightness(HALF)
          overlay?.let { add(it) }
        }
        fill(Fill.Solid(fill))
      }

    val plan =
      when (val verdict = filmstrip.plan(composition, ExportSpec())) {
        is Verdict.Capable -> verdict.plan
        is Verdict.Degraded -> verdict.plan
        is Verdict.Incapable -> error(verdict.reasons.joinToString { it.message })
      }
    val finished = filmstrip.export(plan, MediaSink.ofPath(output.absolutePath)).toList().last()
    if (finished is ExportStatus.Failure) error(finished.error.message)
    finished.shouldBeInstanceOf<ExportStatus.Success>()

    return ExportedOverlay(output, plan)
  }

  internal fun watermark(
    corner: Corner = Corner.TopStart,
    opacity: Float = 1f,
    animation: OverlayAnimation? = null,
    image: Size = OVERLAY_SIZE,
  ): ImageOverlay =
    ImageOverlay(
      image = ImageSource.ofBytes(watermarkPng(image)),
      corner = corner,
      opacity = opacity,
      animation = animation,
    )

  internal val watermarkPngs = mutableMapOf<Size, ByteArray>()

  internal fun watermarkPng(size: Size): ByteArray = watermarkPngs.getOrPut(size) { pngOf(OVERLAY_COLOR, size) }
}
