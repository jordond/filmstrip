package dev.jordond.filmstrip.diagnostics

import dev.jordond.filmstrip.Filmstrip
import dev.jordond.filmstrip.FilmstripError
import dev.jordond.filmstrip.InternalFilmstripApi
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.export.EngineComponents
import dev.jordond.filmstrip.player.PlaybackError

/**
 * Emits an event to every registered listener.
 *
 * A listener that throws is ignored: diagnostics are the least important thing in an export, and
 * failing one is not worth failing the render for.
 *
 * @param source Which component is emitting.
 * @param name The event's stable key.
 * @param detail The payload.
 */
@InternalFilmstripApi
public fun EngineComponents.report(
  source: String,
  name: String,
  detail: Map<String, String>,
) {
  if (diagnosticListeners.isEmpty()) return

  val event = DiagnosticEvent(source, name, detail)
  diagnosticListeners.forEach { listener ->
    runCatching { listener.onEvent(event) }
  }
}

internal enum class FailureStage(
  val key: String,
) {
  Playback("playback"),
  Export("export"),
}

internal fun EngineComponents.reportExportFailure(
  reasons: List<FilmstripError>,
  composition: Composition?,
) {
  val platform = reasons.firstNotNullOfOrNull { failureNotes.take(it) }
  if (diagnosticListeners.isEmpty()) return
  reportFailure(
    stage = FailureStage.Export,
    arms = reasons.map { it.code },
    messages = reasons.map { it.message },
    composition = composition,
    platform = platform,
  )
}

internal fun EngineComponents.reportPlaybackFailure(
  error: PlaybackError,
  composition: Composition?,
) {
  val platform = failureNotes.take(error)
  if (diagnosticListeners.isEmpty()) return
  reportFailure(
    stage = FailureStage.Playback,
    arms = listOf(error.code),
    messages = listOf(error.message),
    composition = composition,
    platform = platform,
  )
}

/**
 * Emits one [DiagnosticEvent.RECOVERY] for a playback failure the backend got past on its own.
 *
 * The caller never hears of a failure like this, so the event is the only count of how often it happens. It carries
 * the same platform detail a [DiagnosticEvent.FAILURE] would, and does nothing when no listener is registered.
 *
 * @param failure What the platform said when it failed.
 * @param composition The edit that was playing.
 */
@InternalFilmstripApi
public fun EngineComponents.reportPlaybackRecovery(
  failure: PlatformFailure,
  composition: Composition?,
) {
  if (diagnosticListeners.isEmpty()) return
  val detail =
    buildMap {
      put(DiagnosticEvent.Detail.STAGE, FailureStage.Playback.key)
      put(DiagnosticEvent.Detail.SOURCES, composition?.redactedSources().orEmpty().joinToString(","))
      putPlatform(failure)
    }
  report(failure.backend, DiagnosticEvent.RECOVERY, detail)
}

private fun EngineComponents.reportFailure(
  stage: FailureStage,
  arms: List<String>,
  messages: List<String>,
  composition: Composition?,
  platform: PlatformFailure?,
) {
  val detail =
    buildMap {
      put(DiagnosticEvent.Detail.STAGE, stage.key)
      put(DiagnosticEvent.Detail.ERROR, arms.joinToString(","))
      put(DiagnosticEvent.Detail.MESSAGE, messages.joinToString("\n") { redactLocations(it) })
      put(DiagnosticEvent.Detail.SOURCES, composition?.redactedSources().orEmpty().joinToString(","))
      if (platform != null) putPlatform(platform)
    }
  report(platform?.backend ?: NO_BACKEND, DiagnosticEvent.FAILURE, detail)
}

private fun MutableMap<String, String>.putPlatform(platform: PlatformFailure) {
  platform.code?.let { put(DiagnosticEvent.Detail.ERROR_CODE, it.toString()) }
  platform.codeName?.let { put(DiagnosticEvent.Detail.ERROR_NAME, it) }
  platform.domain?.let { put(DiagnosticEvent.Detail.ERROR_DOMAIN, it) }
  platform.codecName?.let { put(DiagnosticEvent.Detail.CODEC_NAME, it) }
  platform.codecRole?.let { put(DiagnosticEvent.Detail.CODEC_ROLE, it.key) }
  platform.codecFormat?.let { put(DiagnosticEvent.Detail.CODEC_FORMAT, redactLocations(it)) }
  platform.inputMime?.let { put(DiagnosticEvent.Detail.INPUT_MIME, it) }
  platform.inputCodecs?.let { put(DiagnosticEvent.Detail.INPUT_CODECS, it) }
  platform.inputSize?.let { put(DiagnosticEvent.Detail.INPUT_SIZE, it) }
  platform.inputFrameRate?.let { put(DiagnosticEvent.Detail.INPUT_FRAME_RATE, it.toString()) }
  if (platform.causes.isNotEmpty()) {
    put(DiagnosticEvent.Detail.CAUSES, platform.causes.joinToString("\n") { redactLocations(it) })
  }
  if (platform.rootFrames.isNotEmpty()) {
    put(DiagnosticEvent.Detail.ROOT_FRAMES, platform.rootFrames.joinToString("\n") { redactLocations(it) })
  }
}

/**
 * Emits one [DiagnosticEvent.FAILURE] for an export that failed with [reasons] before it reached this instance.
 *
 * It is for a module that fails an export on its own, ahead of the export call, so the failure is heard the same way
 * as one the export call reports. It does nothing when no listener is registered.
 *
 * @param reasons Every reason the export failed.
 * @param composition The edit that was being exported.
 */
@InternalFilmstripApi
public fun Filmstrip.reportExportFailure(
  reasons: List<FilmstripError>,
  composition: Composition,
) {
  components().reportExportFailure(reasons, composition)
}

private const val NO_BACKEND = "filmstrip"
