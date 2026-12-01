package dev.jordond.filmstrip.testing

import dev.jordond.filmstrip.capability.EffectParity
import dev.jordond.filmstrip.capability.FidelityNote
import dev.jordond.filmstrip.capability.ParityNote
import dev.jordond.filmstrip.diagnostics.BackendInfo
import dev.jordond.filmstrip.diagnostics.DiagnosticEvent
import dev.jordond.filmstrip.export.InertNotice
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.player.PreviewInfo

/**
 * Makes the [PreviewInfo] of a 1080p preview drawn at full scale that matches the export exactly.
 *
 * @param outputSize The size the preview frames the output at.
 * @param renderScale How much smaller than [outputSize] the preview draws.
 * @param parity How closely the preview matches the export overall.
 * @param parityNotes Each effect that previews differently, and how.
 * @param fidelity What the preview says about each characteristic of the output.
 * @param inertNotices The effects that change nothing.
 * @return The preview info.
 */
public fun testPreviewInfo(
  outputSize: Size = Size(1920, 1080),
  renderScale: Float = 1f,
  parity: EffectParity = EffectParity.Exact,
  parityNotes: List<ParityNote> = emptyList(),
  fidelity: List<FidelityNote> = emptyList(),
  inertNotices: List<InertNotice> = emptyList(),
): PreviewInfo = PreviewInfo(outputSize, renderScale, parity, parityNotes, fidelity, inertNotices)

/**
 * Makes a [DiagnosticEvent] the ffmpeg backend could emit, with no detail.
 *
 * @param source Which component emitted it.
 * @param name What the event is, one of the names on [DiagnosticEvent.Companion].
 * @param detail The event's payload, keyed by the names on [DiagnosticEvent.Detail].
 * @return The event.
 */
public fun testDiagnosticEvent(
  source: String = "ffmpeg",
  name: String = DiagnosticEvent.TOOLCHAIN,
  detail: Map<String, String> = emptyMap(),
): DiagnosticEvent = DiagnosticEvent(source, name, detail)

/**
 * Makes the [BackendInfo] of the ffmpeg backend.
 *
 * @param name The backend's name, which its diagnostic events carry as their source.
 * @param artifact The artifact the backend ships in.
 * @return The backend info.
 */
public fun testBackendInfo(
  name: String = "ffmpeg",
  artifact: String = "filmstrip-transform-ffmpeg",
): BackendInfo = BackendInfo(name, artifact)
