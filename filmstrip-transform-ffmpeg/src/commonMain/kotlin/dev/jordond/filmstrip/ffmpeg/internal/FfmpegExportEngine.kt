package dev.jordond.filmstrip.ffmpeg.internal

import dev.jordond.filmstrip.CapabilitiesResult
import dev.jordond.filmstrip.FilmstripError
import dev.jordond.filmstrip.InternalFilmstripApi
import dev.jordond.filmstrip.capability.DeviceCapabilities
import dev.jordond.filmstrip.capability.EffectParity
import dev.jordond.filmstrip.diagnostics.DiagnosticEvent
import dev.jordond.filmstrip.diagnostics.DiagnosticEvent.Detail
import dev.jordond.filmstrip.diagnostics.attachFailure
import dev.jordond.filmstrip.diagnostics.report
import dev.jordond.filmstrip.edit.AudioSpec
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.effect.EffectId
import dev.jordond.filmstrip.effect.PreviewClock
import dev.jordond.filmstrip.export.Adjustment
import dev.jordond.filmstrip.export.EngineComponents
import dev.jordond.filmstrip.export.ExportPlan
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.export.ExportStatus
import dev.jordond.filmstrip.export.fileExtension
import dev.jordond.filmstrip.ffmpeg.FfmpegConfig
import dev.jordond.filmstrip.ffmpeg.internal.failure.ffmpegExitFailure
import dev.jordond.filmstrip.ffmpeg.internal.lowering.Invocation
import dev.jordond.filmstrip.ffmpeg.internal.lowering.ReadStill
import dev.jordond.filmstrip.ffmpeg.internal.lowering.RememberedStillReads
import dev.jordond.filmstrip.ffmpeg.internal.lowering.StillAsk
import dev.jordond.filmstrip.ffmpeg.internal.lowering.StillReads
import dev.jordond.filmstrip.ffmpeg.internal.lowering.arguments
import dev.jordond.filmstrip.ffmpeg.internal.lowering.limitAdjustments
import dev.jordond.filmstrip.ffmpeg.internal.lowering.readingGraphFrom
import dev.jordond.filmstrip.ffmpeg.internal.picture.stillPicturesOf
import dev.jordond.filmstrip.ffmpeg.internal.preview.previewAtOfLowering
import dev.jordond.filmstrip.ffmpeg.internal.probe.drift
import dev.jordond.filmstrip.ffmpeg.internal.process.LIVE_FEED_FAILED
import dev.jordond.filmstrip.ffmpeg.internal.process.ProbeAnswer
import dev.jordond.filmstrip.ffmpeg.internal.process.ProgressParser
import dev.jordond.filmstrip.ffmpeg.internal.process.READS_FILES
import dev.jordond.filmstrip.ffmpeg.internal.process.SOURCE_GONE
import dev.jordond.filmstrip.ffmpeg.internal.process.Scratch
import dev.jordond.filmstrip.ffmpeg.internal.process.StderrTail
import dev.jordond.filmstrip.ffmpeg.internal.process.Toolchain
import dev.jordond.filmstrip.ffmpeg.internal.process.ToolchainResult
import dev.jordond.filmstrip.ffmpeg.internal.process.chooseForm
import dev.jordond.filmstrip.ffmpeg.internal.process.classifyExit
import dev.jordond.filmstrip.ffmpeg.internal.process.interruptibly
import dev.jordond.filmstrip.ffmpeg.internal.process.liveFeedFailure
import dev.jordond.filmstrip.ffmpeg.internal.process.missingSource
import dev.jordond.filmstrip.ffmpeg.internal.process.motionFailure
import dev.jordond.filmstrip.ffmpeg.internal.process.motionFeeds
import dev.jordond.filmstrip.ffmpeg.internal.process.motionRuns
import dev.jordond.filmstrip.ffmpeg.internal.process.readablePath
import dev.jordond.filmstrip.ffmpeg.internal.process.resolve
import dev.jordond.filmstrip.ffmpeg.internal.process.scratchFailure
import dev.jordond.filmstrip.ffmpeg.internal.still.FfmpegStillEncoder
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.internal.chainedProber
import dev.jordond.filmstrip.media.MediaBytesFileFailure
import dev.jordond.filmstrip.media.MediaSink
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.media.sinkParentRefusal
import dev.jordond.filmstrip.still.StillEncoder
import dev.jordond.filmstrip.transform.internal.EngineLowering
import dev.jordond.filmstrip.transform.internal.ExportGrade
import dev.jordond.filmstrip.transform.internal.LoweredExport
import dev.jordond.filmstrip.transform.internal.LoweringExportEngine
import dev.jordond.filmstrip.transform.internal.copy.CopyAsk
import dev.jordond.filmstrip.transform.internal.copy.CopyPacketRead
import dev.jordond.filmstrip.transform.internal.copy.CopyPacketWindow
import dev.jordond.filmstrip.transform.internal.copy.withCopyPackets
import dev.jordond.filmstrip.transform.internal.negotiation.Ask
import dev.jordond.filmstrip.transform.internal.probe.OpeningRead
import dev.jordond.filmstrip.transform.internal.probe.PlanningReadResult
import dev.jordond.filmstrip.transform.internal.probe.PlanningReads
import dev.jordond.filmstrip.transform.internal.refusedLowering
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedHdr
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ProducerScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.io.IOException
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem
import kotlinx.io.files.SystemTemporaryDirectory
import kotlin.time.Duration

/**
 * Drives ffmpeg as a separate program.
 *
 * Nothing here fails to construct. The binaries are resolved on first use and their absence is an
 * [FilmstripError.ToolchainMissing] value, so registering the backend on a machine without ffmpeg is
 * as harmless as registering any other backend that cannot run.
 */
@InternalFilmstripApi
public class FfmpegExportEngine internal constructor(
  internal val components: EngineComponents,
  internal val runtime: FfmpegRuntime,
  internal val scratchRoot: Path = SystemTemporaryDirectory,
) : LoweringExportEngine() {
  private val config: FfmpegConfig get() = runtime.config
  private val reportLock = Mutex()

  internal val runs = EngineLowering(components.effectResolvers, ::grade, ::lower, ::run)
  override val lowering: EngineLowering<*> get() = runs

  private val reads =
    PlanningReads(
      prober = chainedProber(components, last = FfmpegProber(runtime)),
      readDevice = { CapabilitiesResult.Success(foundToolchain().unmeasuredDevice()) },
      readOpening = ::openingAtOrBefore,
    )

  private suspend fun openingAtOrBefore(
    source: MediaSource,
    cut: Duration,
  ): OpeningRead {
    val path =
      try {
        withContext(Dispatchers.IO) { readablePath(source, runtime.bytesRoot) }
      } catch (_: MediaBytesFileFailure) {
        null
      } ?: return OpeningRead.At(null)
    return when (val read = runtime.syncSampleAtOrBefore(foundToolchain(), path, cut)) {
      is ProbeAnswer.Answered -> OpeningRead.At(read.value)
      is ProbeAnswer.Expired -> OpeningRead.Failed(read.timedOut())
    }
  }

  private var reportedAvailable: Boolean? = null

  /**
   * An encoder that writes WebP stills through this engine's ffmpeg.
   *
   * It writes the picture with `libwebp` when the ffmpeg this engine resolved was built with it, and says it cannot
   * when it was not. Each call to it spawns its own ffmpeg process, so one encoder serves any number of frames.
   *
   * @return The encoder, which holds this engine's runtime and scratch directory.
   */
  @InternalFilmstripApi
  public fun stillEncoder(): StillEncoder = FfmpegStillEncoder(runtime, scratchRoot)

  override suspend fun capabilities(): CapabilitiesResult =
    when (val result = toolchain()) {
      is ToolchainResult.Unavailable -> {
        CapabilitiesResult.Failure(result.error)
      }
      is ToolchainResult.Available -> {
        device(result.toolchain)
      }
    }

  override fun parityOf(specId: EffectId): EffectParity? = FfmpegParity.of(specId)

  private suspend fun toolchain(): ToolchainResult {
    val result = runtime.toolchain()
    val available = result is ToolchainResult.Available

    reportLock.withLock {
      if (reportedAvailable == available) return@withLock
      reportedAvailable = available

      when (result) {
        is ToolchainResult.Unavailable -> {
          components.report(
            source = BACKEND,
            name = DiagnosticEvent.TOOLCHAIN,
            detail =
              mapOf(
                Detail.FOUND to (result.error.foundVersion ?: "nothing"),
                Detail.REASON to result.error.message,
              ),
          )
        }
        is ToolchainResult.Available -> {
          components.report(
            source = BACKEND,
            name = DiagnosticEvent.TOOLCHAIN,
            detail =
              mapOf(
                Detail.FFMPEG to result.toolchain.ffmpeg,
                Detail.FFPROBE to result.toolchain.ffprobe,
                Detail.VERSION to result.toolchain.version.printed,
                Detail.BANNER to result.toolchain.version.banner,
              ),
          )
        }
      }
    }

    return result
  }

  private suspend fun lower(
    composition: Composition,
    spec: ExportSpec,
    layoutSize: Size?,
    grade: ResolvedHdr?,
    previewClock: PreviewClock?,
  ): LoweredExport<FfmpegRun> {
    val previewAt = previewAtOfLowering()
    val toolchain =
      when (val result = toolchain()) {
        is ToolchainResult.Unavailable -> return refusedLowering(result.error)
        is ToolchainResult.Available -> result.toolchain
      }

    val read =
      when (val result = reads.read(composition)) {
        is PlanningReadResult.Failed -> return refusedLowering(result.error)
        is PlanningReadResult.Read -> result
      }
    val colors =
      when (val result = runtime.sourceColorsOf(toolchain, composition, ::sourcePath)) {
        is SourceColorRead.Refused -> return refusedLowering(result.error)
        is SourceColorRead.Read -> result
      }
    val planner =
      FfmpegPlanner(toolchain, components.effectResolvers, runtime.bytesRoot, components.audioEffectResolvers)
    val askOf = { device: DeviceCapabilities ->
      Ask(
        spec,
        device,
        read.infos,
        read.openings,
        layoutSize,
        grade,
        previewClock = previewClock,
        undecodable = read.undecodable,
      )
    }
    val reading = EncoderReading(toolchain).takeIf { planner.opensSources(composition) }
    reading?.settle(runtime) { planner.encoderAskOf(composition, askOf(it)) }?.let { planned ->
      if (planned is PlannedDevice.Refused) return refusedLowering(planned.error)
    }
    var lowered: LoweredExport<Invocation>
    var ask: Ask
    var stills: Map<StillAsk, ReadStill> = emptyMap()
    val stillReads = RememberedStillReads { stillPicturesOf(toolchain, it) }
    while (true) {
      ask =
        when (
          val withPackets =
            askWithCopyPackets(
              toolchain,
              planner,
              composition,
              askOf(reading?.device() ?: read.device),
            )
        ) {
          is CopyAsk.Refused -> return refusedLowering(withPackets.error)
          is CopyAsk.Asked -> withPackets.ask
        }
      val looped =
        when (
          val result =
            runtime.loopedReadsOf(toolchain, interruptibly { planner.loopedAsksOf(composition, ask) }, ::sourcePath)
        ) {
          is LoopedReads.Refused -> return refusedLowering(result.error)
          is LoopedReads.Read -> result.byKey
        }
      val stillAsks = interruptibly { planner.stillAsksOf(composition, ask) }
      stills =
        when (val result = stillReads.readFor(stillAsks)) {
          is StillReads.Refused -> return refusedLowering(result.error)
          is StillReads.Read -> result.byAsk
        }
      lowered =
        interruptibly {
          planner.lower(
            composition,
            ask,
            sdColors = colors.sdColors,
            bt709Sources = colors.bt709Sources,
            untaggedSources = colors.untaggedSources,
            tailFormatSources = colors.tailFormatSources,
            loopedReads = looped,
            stills = stills,
            previewAt = previewAt,
            decodes = colors.decodes,
            starts = colors.starts,
          )
        }
      val revision = reading?.revision ?: break
      val export = lowered.export
      val fallback =
        reading.settle(runtime, readsHdrForRefusal = false) {
          planner.fallbackEncoderAskOf(composition, askOf(it), export)
        }
      if (fallback is PlannedDevice.Refused) return refusedLowering(fallback.error)
      if (reading.revision == revision) break
    }
    if (lowered.export.fallbackCopyWindow != null) {
      val export = planner.withFallbackCopyPackets(composition, ask, lowered.export) { readCopyPackets(toolchain, it) }
      return LoweredExport(export, null)
    }
    val graph = lowered.graph
    val negotiated = lowered.export.composition
    if (graph == null || negotiated == null) return LoweredExport(lowered.export, null)
    return LoweredExport(
      lowered.export,
      FfmpegRun(
        toolchain,
        graph,
        negotiated.adjustments + stills.values.limitAdjustments(),
      ),
    )
  }

  private suspend fun askWithCopyPackets(
    toolchain: Toolchain,
    planner: FfmpegPlanner,
    composition: Composition,
    ask: Ask,
  ): CopyAsk {
    val window = interruptibly { planner.copyPacketWindowOf(composition, ask) }
    return ask.withCopyPackets(window) { readCopyPackets(toolchain, it) }
  }

  private suspend fun readCopyPackets(
    toolchain: Toolchain,
    window: CopyPacketWindow,
  ): CopyPacketRead =
    sourcePath(window.source)?.let { runtime.copyPackets(toolchain, it, window.from, window.to) }
      ?: CopyPacketRead.Failed(READS_FILES)

  private suspend fun sourcePath(source: MediaSource): String? =
    try {
      withContext(Dispatchers.IO) { readablePath(source, runtime.bytesRoot) }
    } catch (_: MediaBytesFileFailure) {
      null
    }

  private suspend fun grade(
    composition: Composition,
    spec: ExportSpec,
  ): ExportGrade {
    val toolchain =
      when (val result = toolchain()) {
        is ToolchainResult.Unavailable -> return ExportGrade.Refused(result.error)
        is ToolchainResult.Available -> result.toolchain
      }
    return when (val read = reads.read(composition)) {
      is PlanningReadResult.Failed -> {
        ExportGrade.Refused(read.error)
      }
      is PlanningReadResult.Read -> {
        val planner =
          FfmpegPlanner(toolchain, components.effectResolvers, runtime.bytesRoot, components.audioEffectResolvers)
        val askOf = { device: DeviceCapabilities ->
          Ask(spec, device, read.infos, read.openings, undecodable = read.undecodable)
        }
        val asked =
          if (planner.opensSources(composition)) {
            val reading = EncoderReading(toolchain)
            when (val planned = reading.settle(runtime) { planner.encoderAskOf(composition, askOf(it)) }) {
              is PlannedDevice.Refused -> return ExportGrade.Refused(planned.error)
              is PlannedDevice.Settled -> askOf(planned.device)
            }
          } else {
            askOf(read.device)
          }
        when (val withPackets = askWithCopyPackets(toolchain, planner, composition, asked)) {
          is CopyAsk.Refused -> ExportGrade.Refused(withPackets.error)
          is CopyAsk.Asked -> interruptibly { planner.exportGradeOf(composition, withPackets.ask) }
        }
      }
    }
  }

  private suspend fun foundToolchain(): Toolchain =
    checkNotNull((runtime.toolchain() as? ToolchainResult.Available)?.toolchain) { NO_TOOLCHAIN }

  private fun run(
    graph: FfmpegRun,
    plan: ExportPlan,
    to: MediaSink,
  ): Flow<ExportStatus> = channelFlow { runInvocation(graph, plan, to) }.buffer(Channel.UNLIMITED)

  private suspend fun ProducerScope<ExportStatus>.runInvocation(
    graph: FfmpegRun,
    plan: ExportPlan,
    to: MediaSink,
  ) {
    val extension = plan.output.container.fileExtension(audioOnly = plan.composition.audio == AudioSpec.AudioOnly)
    val sink =
      when (val resolved = Scratch.resolveSink(to, extension, scratchRoot)) {
        is Scratch.SinkResult.Refused -> return send(ExportStatus.Failure(resolved.error))
        is Scratch.SinkResult.Ready -> resolved
      }
    var delivered = false
    try {
      runResolved(graph, plan, sink) { delivered = true }
    } finally {
      if (sink.temporary && !delivered) SystemFileSystem.delete(Path(sink.path), mustExist = false)
    }
  }

  private suspend fun ProducerScope<ExportStatus>.runResolved(
    graph: FfmpegRun,
    plan: ExportPlan,
    sink: Scratch.SinkResult.Ready,
    onDelivered: () -> Unit,
  ) {
    val (toolchain, planned, adjustments) = graph
    val outputPath = sink.path
    sinkParentRefusal(outputPath)?.let { return send(ExportStatus.Failure(it)) }

    val scratch =
      try {
        Scratch.create(scratchRoot)
      } catch (failure: IOException) {
        return send(ExportStatus.Failure(scratchFailure(failure)))
      }
    val chosen = chooseForm(planned, Duration.ZERO, runtime.bindFeeds)
    val invocation = chosen.invocation
    val motion =
      try {
        invocation.motionFeeds(scratch) { count -> runtime.bindMotion(toolchain, count) }
      } catch (failure: IOException) {
        chosen.feeds?.close()
        scratch.delete()
        return send(ExportStatus.Failure(scratchFailure(failure)))
      }
    try {
      val inputs =
        try {
          invocation.inputs.map { scratch.resolve(it.source, chosen.feeds, motion) }
        } catch (failure: IOException) {
          return send(ExportStatus.Failure(scratchFailure(failure)))
        }
      inputs.missingSource()?.let {
        return send(
          ExportStatus.Failure(FilmstripError.SourceUnreadable(it, SOURCE_GONE)),
        )
      }

      val (command, spawned, moving) =
        try {
          val resolvedSidecars = invocation.sidecars.map { scratch.write(it) }
          val command = invocation.arguments(toolchain, config, inputs.map { it.path }, resolvedSidecars, outputPath)
          val moving = motion?.let { invocation.motionRuns(toolchain, scratch, inputs, previewAt = null) }.orEmpty()
          Triple(command, command.readingGraphFrom(scratch), moving)
        } catch (failure: IOException) {
          return send(ExportStatus.Failure(scratchFailure(failure)))
        }

      send(ExportStatus.Started)

      val progress = ProgressParser(invocation.duration.inWholeMicroseconds)
      val stderr = StderrTail()
      components.report(BACKEND, DiagnosticEvent.INVOCATION, invocationDetails(command, chosen.fallback))

      chosen.feeds?.start()
      motion?.start(moving, Duration.ZERO)
      val exitCode =
        runtime.stream(
          command = spawned,
          onStdout = { line ->
            progress.accept(line)?.let {
              trySend(it)
              it.position?.let { reached -> motion?.reached(reached) }
            }
          },
          onStderr = stderr::accept,
          secret = motion?.secret,
        )

      (chosen.feeds?.failure()?.let(::liveFeedFailure) ?: motion?.failure()?.let(::motionFailure))?.let {
        val error = classifyExit(LIVE_FEED_FAILED, it, outputPath)
        components.attachFailure(error, ffmpegExitFailure(LIVE_FEED_FAILED))
        return send(ExportStatus.Failure(error))
      }

      if (exitCode != 0) {
        val error =
          classifyExit(
            exitCode = exitCode,
            stderr = stderr.text(),
            sink = outputPath,
            inputs = inputs,
            missingSource = inputs.missingSource(),
            sinkParentMissing = sinkParentRefusal(outputPath) != null,
          )
        components.attachFailure(error, ffmpegExitFailure(exitCode))
        return send(ExportStatus.Failure(error))
      }

      val written =
        when (val read = runtime.reprobe(toolchain, outputPath)) {
          is ProbeAnswer.Expired -> {
            return send(ExportStatus.Failure(read.timedOut()))
          }
          is ProbeAnswer.Answered -> {
            read.value ?: return send(ExportStatus.Failure(FilmstripError.SinkUnwritable(outputPath, NOT_READABLE)))
          }
        }

      drift(plan, written)?.let {
        return send(ExportStatus.Failure(FilmstripError.Underlying(null, it)))
      }

      onDelivered()
      send(
        ExportStatus.Success(
          output = sink.output,
          info = written,
          adjustments = adjustments,
        ),
      )
    } finally {
      chosen.feeds?.close()
      motion?.close()
      scratch.delete()
    }
  }

  private suspend fun device(toolchain: Toolchain): CapabilitiesResult =
    runtime.capabilities { runtime.measureCapabilities(toolchain) }

  internal data class FfmpegRun(
    val toolchain: Toolchain,
    val invocation: Invocation,
    val adjustments: List<Adjustment>,
  )

  internal companion object {
    const val BACKEND = "ffmpeg"

    private const val NO_TOOLCHAIN = "The sources were read before a toolchain was found."

    private const val NOT_READABLE =
      "ffmpeg reported success but the output could not be probed, so nothing usable was written."
  }
}
