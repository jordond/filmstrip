package dev.jordond.filmstrip.internal

import dev.jordond.filmstrip.CapabilitiesResult
import dev.jordond.filmstrip.ComponentRegistry
import dev.jordond.filmstrip.Filmstrip
import dev.jordond.filmstrip.FilmstripError
import dev.jordond.filmstrip.FilmstripImplementation
import dev.jordond.filmstrip.capability.EffectParity
import dev.jordond.filmstrip.diagnostics.BackendInfo
import dev.jordond.filmstrip.diagnostics.reportExportFailure
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.effectsRevision
import dev.jordond.filmstrip.effect.EffectId
import dev.jordond.filmstrip.export.ExportEngine
import dev.jordond.filmstrip.export.ExportPlan
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.export.ExportStatus
import dev.jordond.filmstrip.export.Verdict
import dev.jordond.filmstrip.geometry.outputHeightRefusal
import dev.jordond.filmstrip.media.FrameResult
import dev.jordond.filmstrip.media.MediaProber
import dev.jordond.filmstrip.media.MediaSink
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.media.ProbeResult
import dev.jordond.filmstrip.player.PlayerConfig
import dev.jordond.filmstrip.player.VideoPlayer
import dev.jordond.filmstrip.thumbnail.ThumbnailRequest
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.asFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.time.Duration

@OptIn(FilmstripImplementation::class)
internal class DefaultFilmstrip(
  private val components: ComponentRegistry,
) : Filmstrip {
  override val backends: List<BackendInfo> get() = components.backends

  override fun components(): ComponentRegistry = components

  private val prober: MediaProber by lazy { chainedProber(components) }

  private val exportEngine: ExportEngine? by lazy {
    components.exportEngineFactories.firstNotNullOfOrNull { it.create(components) }
  }

  override suspend fun probe(source: MediaSource): ProbeResult = prober.probe(source)

  override suspend fun capabilities(): CapabilitiesResult =
    exportEngine?.capabilities() ?: CapabilitiesResult.Failure(missingTransform("capabilities"))

  override suspend fun plan(
    composition: Composition,
    spec: ExportSpec,
  ): Verdict {
    val engine =
      exportEngine
        ?: return Verdict.Incapable(listOf(missingTransform("plan")), withoutUnsupported = null)
    return engine.plan(composition, spec)
  }

  override fun export(
    plan: ExportPlan,
    to: MediaSink,
  ): Flow<ExportStatus> =
    flow {
      val engine = exportEngine
      if (engine == null) {
        emit(ExportStatus.Failure(missingTransform("export")))
      } else {
        emitAll(engine.run(plan, to).withDropped(plan))
      }
    }.reportingFailures(plan.composition)

  override fun export(
    composition: Composition,
    spec: ExportSpec,
    to: MediaSink,
  ): Flow<ExportStatus> {
    val engine =
      exportEngine
        ?: return flowOf(ExportStatus.Failure(missingTransform("export"))).reportingFailures(composition)
    return flow {
      when (val verdict = engine.plan(composition, spec)) {
        is Verdict.Capable -> {
          emitAll(engine.run(verdict.plan, to))
        }
        is Verdict.Degraded -> {
          emit(ExportStatus.Adjusted(verdict.adjustments))
          emitAll(engine.run(verdict.plan, to))
        }
        is Verdict.Incapable -> {
          emit(ExportStatus.Failure(verdict.reasons))
        }
      }
    }.reportingFailures(composition)
  }

  override suspend fun frame(
    composition: Composition,
    at: Duration,
    heightPx: Int?,
    exportSpec: ExportSpec,
  ): FrameResult {
    outputHeightRefusal(heightPx)?.let { return FrameResult.Failure(it) }
    return thumbnails.frame(
      ThumbnailRequest(
        composition = composition,
        position = at,
        heightPx = heightPx,
        effectsRevision = composition.effectsRevision(),
        precise = true,
        exportSpec = exportSpec,
      ),
    )
  }

  override fun frames(
    composition: Composition,
    at: List<Duration>,
    heightPx: Int?,
    exportSpec: ExportSpec,
  ): Flow<FrameResult> {
    val refusal = outputHeightRefusal(heightPx) ?: return thumbnails.frames(composition, at, heightPx, exportSpec)
    return at.map { FrameResult.Failure(refusal) }.asFlow()
  }

  override fun preview(
    composition: Composition,
    config: PlayerConfig,
  ): VideoPlayer {
    val engine =
      components.playerEngineFactories.firstNotNullOfOrNull { it.create(config, components) }
        ?: return MissingEnginePlayer(MISSING_PLAYER)
    return EngineVideoPlayer(engine, composition, components)
  }

  override fun parityOf(specId: EffectId): EffectParity? = exportEngine?.parityOf(specId)

  private val thumbnails = ThumbnailDispatcher(components)

  private fun ExportEngine.run(
    plan: ExportPlan,
    to: MediaSink,
  ): Flow<ExportStatus> = flow { exportLock.withLock { emitAll(export(plan, to)) } }

  private fun Flow<ExportStatus>.withDropped(plan: ExportPlan): Flow<ExportStatus> =
    if (plan.droppedEffects.isEmpty()) {
      this
    } else {
      map { status ->
        if (status is ExportStatus.Success) {
          ExportStatus.Success(status.output, status.info, status.adjustments + plan.droppedEffects)
        } else {
          status
        }
      }
    }

  private fun Flow<ExportStatus>.reportingFailures(composition: Composition): Flow<ExportStatus> =
    onEach { status ->
      if (status is ExportStatus.Failure) components.reportExportFailure(status.reasons, composition)
    }

  private fun missingTransform(operation: String): FilmstripError.BackendMissing =
    FilmstripError.BackendMissing(
      artifact = EXPORT_BACKEND.artifact,
      message =
        "`$operation` needs an export backend. Add ${EXPORT_BACKEND.artifact}, which registers itself, " +
          "or call ${EXPORT_BACKEND.registration} on a builder with autoRegister(false). Registered export engine " +
          "factories: ${components.exportEngineFactories.size}.",
    )

  private companion object {
    val MISSING_PLAYER =
      "`preview` needs a playback backend. Add dev.jordond.filmstrip:filmstrip-player, which registers " +
        "itself, or call playerBackend() on a builder with autoRegister(false)."
  }
}

private val exportLock = Mutex()
