package dev.jordond.filmstrip.transform.internal.negotiation

import dev.jordond.filmstrip.CompositionProblem
import dev.jordond.filmstrip.InternalFilmstripApi
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.TrackContent
import dev.jordond.filmstrip.effect.EffectId
import dev.jordond.filmstrip.export.CopyBlocker
import dev.jordond.filmstrip.export.ExportPath
import dev.jordond.filmstrip.export.HdrMode
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.media.heldFor
import dev.jordond.filmstrip.transform.internal.copy.CopySupport
import dev.jordond.filmstrip.transform.internal.copy.copyBlockers
import dev.jordond.filmstrip.transform.internal.copy.copyOpening
import dev.jordond.filmstrip.transform.internal.copy.exportPath
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedHdr

internal fun gradeOf(
  edit: Composition,
  ask: Ask,
  framing: Framing,
  copySupport: CopySupport,
  canToneMap: Boolean,
  toneMapLimit: (List<MediaSource>) -> String?,
  solidGradeLimit: () -> String? = { null },
): Phase<Grade> {
  val sourceTransfers =
    edit.tracks
      .filter { it.content != TrackContent.Audio }
      .flatMap { it.clips }
      .filterNot { it.source is MediaSource.Solid }
      .mapNotNull { ask.infos[it.source]?.video }
      .mapTo(mutableSetOf()) { it.hdrTransfer }
  val sourceIsHdr = sourceTransfers.any { it != null }
  val gradesAgree = sourceTransfers.size == 1
  val onlyClip =
    edit.tracks
      .singleOrNull()
      ?.clips
      ?.singleOrNull()
  val copyOpening = onlyClip?.let { copyOpening(it, ask.openings[it.source]) }
  val copy =
    copyBlockers(
      support = copySupport,
      edit = edit,
      spec = ask.spec,
      heightPx = framing.heightPx,
      sourceSize = framing.firstVideo.displaySize,
      requestedSize = framing.requestedSize,
      copyOpening = copyOpening,
      info = ask.infos.getValue(framing.firstClip.source),
      copyPackets = ask.copyPackets,
    )
  val blockers = copy.blockers
  val copyKeepsHdr = blockers.isEmpty()
  val sdrForcedBy = if (sourceIsHdr) edit.effectsThatRequireSdr() else emptyList()
  val solidLimit =
    if (sourceIsHdr && ask.grade == null && ask.spec.hdr != HdrMode.ToneMapToSdr && edit.laysSolid()) {
      solidGradeLimit()
    } else {
      null
    }
  val hdr =
    ask.grade
      ?: resolveHdr(
        ask.spec.hdr,
        sourceIsHdr,
        gradesAgree,
        ask.device.supportsHdrEncoding,
        canToneMap,
        copyKeepsHdr,
        needsSdr = sdrForcedBy.isNotEmpty() || solidLimit != null,
      )
      ?: return Phase.Refused(
        invalid(
          CompositionProblem.HdrGradeConflict,
          when {
            ask.spec.hdr == HdrMode.KeepHdr && sdrForcedBy.isNotEmpty() -> keepRefusedBy(sdrForcedBy)
            ask.spec.hdr == HdrMode.KeepHdr && solidLimit != null -> "$solidLimit $KEEP_REFUSED_BY_SOLID"
            !canToneMap -> NO_HDR_PATH
            !gradesAgree -> MIXED_GRADES
            else -> NO_HDR_ENCODER
          },
        ),
      )
  if (hdr == ResolvedHdr.ToneMap) {
    toneMapLimit(
      drawnSdrSources(edit, ask),
    )?.let { return Phase.Refused(invalid(CompositionProblem.HdrGradeConflict, it)) }
  }
  val path = exportPath(copyKeepsHdr, hdr)

  return Phase.Next(
    Grade(
      sourceIsHdr = sourceIsHdr,
      gradesAgree = gradesAgree,
      hdr = hdr,
      hdrTransfer = if (hdr == ResolvedHdr.Keep) sourceTransfers.singleOrNull() else null,
      encodesHdr = sourceIsHdr && hdr == ResolvedHdr.Keep && !copyKeepsHdr,
      path = path,
      copyBlockedBy =
        if (copyKeepsHdr && path != ExportPath.Copy) listOf(CopyBlocker.GradeMustToneMap) else blockers,
      copyOpensAt = copyOpening.takeIf { path == ExportPath.Copy },
      copyContainer = copy.container,
      sdrForcedBy = sdrForcedBy,
      solidLimit = solidLimit,
    ),
  )
}

private fun Composition.laysSolid(): Boolean =
  tracks
    .filter { it.content != TrackContent.Audio }
    .any { track -> track.clips.any { it.source is MediaSource.Solid } }

private fun drawnSdrSources(
  edit: Composition,
  ask: Ask,
): List<MediaSource> =
  edit.tracks
    .filter { it.content != TrackContent.Audio }
    .flatMap { it.clips }
    .map { it.source }
    .distinct()
    .filter { source ->
      source.heldFor == null && ask.infos[source]?.video?.let { it.hdrTransfer == null } == true
    }

/**
 * The id of every effect anywhere in this edit that needs SDR frames, once each, in the order they are written.
 *
 * An inert effect is taken out of the edit before it draws, so it needs nothing.
 */
@InternalFilmstripApi
public fun Composition.effectsThatRequireSdr(): List<EffectId> =
  (effects + tracks.flatMap { track -> track.effects + track.clips.flatMap { it.effects } })
    .filter { it.requiresSdr && !it.isInert }
    .map { it.id }
    .distinct()

private fun keepRefusedBy(ids: List<EffectId>): String =
  "HdrMode.KeepHdr cannot keep this grade, since ${ids.joinToString()} needs SDR frames. Use HdrMode.Auto or " +
    "HdrMode.ToneMapToSdr to bring it down to SDR, or take the effect out."

private const val KEEP_REFUSED_BY_SOLID =
  "Use HdrMode.Auto or HdrMode.ToneMapToSdr to bring it down to SDR, or take the solid out."

private const val NO_HDR_ENCODER =
  "HDR was required and this device cannot encode it. Use HdrMode.Auto to tone-map instead."

private const val NO_HDR_PATH =
  "This source carries an HDR grade and this engine can neither encode it nor tone-map it, so " +
    "there is nowhere to put it."

private const val MIXED_GRADES =
  "These sources do not share one HDR transfer, so no single grade describes the output. Use " +
    "HdrMode.Auto or HdrMode.ToneMapToSdr to bring them down to SDR together."
