package dev.jordond.filmstrip.internal

import dev.jordond.filmstrip.CapabilitiesResult
import dev.jordond.filmstrip.ComponentRegistry
import dev.jordond.filmstrip.Filmstrip
import dev.jordond.filmstrip.FilmstripError
import dev.jordond.filmstrip.FilmstripImplementation
import dev.jordond.filmstrip.FilmstripVersion
import dev.jordond.filmstrip.capability.EffectParity
import dev.jordond.filmstrip.diagnostics.BackendInfo
import dev.jordond.filmstrip.diagnostics.reportExportFailure
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.effect.EffectId
import dev.jordond.filmstrip.export.ExportPlan
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.export.ExportStatus
import dev.jordond.filmstrip.export.Verdict
import dev.jordond.filmstrip.media.FrameResult
import dev.jordond.filmstrip.media.MediaSink
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.media.ProbeResult
import dev.jordond.filmstrip.player.PlaybackError
import dev.jordond.filmstrip.player.PlayerConfig
import dev.jordond.filmstrip.player.VideoPlayer
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.asFlow
import kotlinx.coroutines.flow.flow
import kotlin.time.Duration

internal class VersionSkew(
  val artifact: String,
  val version: String,
)

@OptIn(FilmstripImplementation::class)
internal class MismatchedFilmstrip(
  private val components: ComponentRegistry,
  skews: List<VersionSkew>,
) : Filmstrip {
  override val backends: List<BackendInfo> get() = components.backends

  override fun components(): ComponentRegistry = components

  private val error: FilmstripError.VersionMismatch

  init {
    require(skews.isNotEmpty()) { "A mismatched instance needs at least one mismatch." }
    val first = skews.first()
    val named = skews.joinToString { "${it.artifact} ${it.version}" }
    error =
      FilmstripError.VersionMismatch(
        artifact = first.artifact,
        artifactVersion = first.version,
        coreVersion = FilmstripVersion.name,
        message =
          "Filmstrip artifacts built for another version are on the classpath and were not registered: $named. " +
            "filmstrip-core is ${FilmstripVersion.name}. Give every filmstrip artifact one version, or import " +
            "dev.jordond.filmstrip:filmstrip-bom.",
      )
  }

  override suspend fun probe(source: MediaSource): ProbeResult = ProbeResult.Failure(error)

  override suspend fun capabilities(): CapabilitiesResult = CapabilitiesResult.Failure(error)

  override suspend fun plan(
    composition: Composition,
    spec: ExportSpec,
  ): Verdict = Verdict.Incapable(listOf(error), withoutUnsupported = null)

  override fun export(
    plan: ExportPlan,
    to: MediaSink,
  ): Flow<ExportStatus> = failed(plan.composition)

  override fun export(
    composition: Composition,
    spec: ExportSpec,
    to: MediaSink,
  ): Flow<ExportStatus> = failed(composition)

  override suspend fun frame(
    composition: Composition,
    at: Duration,
    heightPx: Int?,
    exportSpec: ExportSpec,
  ): FrameResult = FrameResult.Failure(error)

  override fun frames(
    composition: Composition,
    at: List<Duration>,
    heightPx: Int?,
    exportSpec: ExportSpec,
  ): Flow<FrameResult> = at.map { FrameResult.Failure(error) }.asFlow()

  override fun preview(
    composition: Composition,
    config: PlayerConfig,
  ): VideoPlayer =
    MissingEnginePlayer(
      PlaybackError.VersionMismatch(error.artifact, error.artifactVersion, error.coreVersion, error.message),
    )

  override fun parityOf(specId: EffectId): EffectParity? = null

  private fun failed(composition: Composition): Flow<ExportStatus> =
    flow {
      components.reportExportFailure(listOf(error), composition)
      emit(ExportStatus.Failure(listOf(error)))
    }
}
