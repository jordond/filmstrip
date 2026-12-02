package dev.jordond.filmstrip.transform.internal.negotiation

import dev.jordond.filmstrip.CompositionProblem
import dev.jordond.filmstrip.FilmstripError
import dev.jordond.filmstrip.codec.AudioCodec
import dev.jordond.filmstrip.codec.Bitrate
import dev.jordond.filmstrip.effect.EffectId
import dev.jordond.filmstrip.export.Adjustment
import dev.jordond.filmstrip.export.AdjustmentKind
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.export.HdrMode
import dev.jordond.filmstrip.export.OutputFormat
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.transform.internal.encode.audioBitrateRangeOf
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedHdr

/**
 * Everything an export gave up against what [spec] asked for, in the order a caller reads it.
 *
 * @param degraded Each effect id paired with each thing a resolver gave up realizing it, in chain order.
 * @param dropped The effect ids the negotiation left out because the device cannot run them.
 */
internal fun concessionsOf(
  spec: ExportSpec,
  framing: Framing,
  grade: Grade,
  encoding: Encoding,
  audio: CodecChoice<AudioCodec>,
  output: OutputFormat,
  degraded: List<Pair<EffectId, String>>,
  dropped: Set<EffectId>,
): List<Concession> =
  buildList {
    encoding.video.fallback?.let(::add)
    audio.fallback?.let(::add)
    resolutionClamp(framing, encoding)?.let(::add)
    encoding.bitrateClamp?.let(::add)
    audioBitrateClamp(spec, output)?.let(::add)
    val frameRate = encoding.target.frameRate
    val requestedRate = spec.frameRate
    if (requestedRate != null && requestedRate != frameRate) {
      add(
        concession(
          kind = AdjustmentKind.FrameRateClamped,
          requested = "$requestedRate",
          resolved = "$frameRate",
          message = "The encoder does not accept $requestedRate, so $frameRate is used instead.",
        ),
      )
    }
    // Auto is the only mode that lands somewhere the caller did not name, so it is the only one
    // with anything to report. ToneMapToSdr asked for exactly this, and honouring a request is not
    // an adjustment to it.
    if (grade.sourceIsHdr && grade.hdr == ResolvedHdr.ToneMap && spec.hdr == HdrMode.Auto) {
      add(
        concession(
          kind = AdjustmentKind.HdrToneMapped,
          requested = spec.hdr.name,
          resolved = HdrMode.ToneMapToSdr.name,
          // Auto reaches a tone map four ways, and a device that encodes HDR fine still gets here on a mix, under an
          // effect that needs SDR or beside a solid it cannot lay on the grade, so the message follows which it was.
          message =
            when {
              grade.sdrForcedBy.isNotEmpty() -> toneMappedFor(grade.sdrForcedBy)
              grade.solidLimit != null -> "${grade.solidLimit} The grade is tone-mapped to SDR."
              grade.gradesAgree -> TONE_MAPPED
              else -> TONE_MAPPED_MIXED
            },
        ),
      )
    }
    degraded.distinct().forEach { (id, message) ->
      add(concession(AdjustmentKind.EffectApproximated, id.value, "approximated", message))
    }
    dropped.forEach { id ->
      add(concession(AdjustmentKind.EffectDropped, id.value, "removed", "$id $DROPPED"))
    }
  }

/**
 * The frame the encoder moved away from the requested one, or null when it took it as asked.
 */
private fun resolutionClamp(
  framing: Framing,
  encoding: Encoding,
): Concession? {
  val requestedSize = framing.requestedSize
  val outputSize = encoding.outputSize
  if (requestedSize == outputSize) return null

  val message =
    when {
      encoding.underFloor -> {
        "This export encodes into ${checkNotNull(encoding.floor).describe()} at least, so the frame is scaled " +
          "up to reach it and keeps its shape."
      }
      encoding.overCeiling -> {
        "This export encodes into ${checkNotNull(encoding.ceiling).describe()} at most, so the frame is scaled " +
          "down to fit inside it and keeps its shape."
      }
      else -> {
        "The encoder wants aligned dimensions, so the height rounds down and the width follows the aspect."
      }
    }
  return Concession(
    Adjustment(AdjustmentKind.ResolutionClamped, requestedSize.describe(), outputSize.describe(), message),
    FilmstripError.UnsupportedResolution(requestedSize, encoding.ceiling ?: outputSize, message),
  )
}

private fun concession(
  kind: AdjustmentKind,
  requested: String,
  resolved: String,
  message: String,
): Concession = Concession(Adjustment(kind, requested, resolved, message), strictRefusal(kind, message))

/**
 * What a strict spec is refused with in place of an [Adjustment] of [kind], worded by [message].
 */
internal fun strictRefusal(
  kind: AdjustmentKind,
  message: String,
): FilmstripError = invalid(CompositionProblem.StrictRefused(kind), message)

private fun Size.describe(): String = "${width}x$height"

private fun toneMappedFor(ids: List<EffectId>): String =
  "${ids.joinToString()} needs SDR frames, so the grade is tone-mapped to SDR."

private const val TONE_MAPPED = "This device cannot encode HDR, so the grade is tone-mapped to SDR."

private const val TONE_MAPPED_MIXED =
  "These sources do not share one HDR transfer, so no single grade describes the output and " +
    "they are tone-mapped to SDR together."

private const val DROPPED = "cannot run on this device and is not in this plan."

/**
 * The concession made when the audio bitrate the spec asks for sits outside the range the output's codec takes.
 */
private fun audioBitrateClamp(
  spec: ExportSpec,
  output: OutputFormat,
): Concession? {
  val asked = spec.audioBitrate ?: return null
  val resolved = output.audioBitrate ?: return null
  if (asked == resolved) return null
  val channels = checkNotNull(output.audioFormat).channelCount
  val range = checkNotNull(audioBitrateRangeOf(output.audioCodec, channels))
  return concession(
    kind = AdjustmentKind.BitrateClamped,
    requested = "$asked",
    resolved = "$resolved",
    message =
      "${output.audioCodec} takes ${Bitrate(range.first)} to ${Bitrate(range.last)} for $channels channels, " +
        "so the audio bitrate is held at $resolved.",
  )
}
