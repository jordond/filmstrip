package dev.jordond.filmstrip.transform.internal.negotiation

import dev.jordond.filmstrip.FilmstripError
import dev.jordond.filmstrip.codec.Bitrate
import dev.jordond.filmstrip.codec.VideoCodec
import dev.jordond.filmstrip.effect.RenderCapabilities
import dev.jordond.filmstrip.export.Adjustment
import dev.jordond.filmstrip.export.AdjustmentKind
import dev.jordond.filmstrip.export.ExportPath
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.export.VideoRate
import dev.jordond.filmstrip.geometry.MAX_STILL_FRAME
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.videoCodecOf
import dev.jordond.filmstrip.transform.internal.encode.DEFAULT_QUALITY
import dev.jordond.filmstrip.transform.internal.encode.keyFrameIntervalOf
import dev.jordond.filmstrip.transform.internal.encode.resolveVideoBitrate

internal fun encodingOf(
  ask: Ask,
  framing: Framing,
  grade: Grade,
  streams: Streams,
  ladder: List<VideoCodec>,
  hdrLadder: List<VideoCodec>,
  renderCapabilities: (Size, Boolean) -> RenderCapabilities,
): Phase<Encoding> {
  val spec = ask.spec
  val sourceCodec = videoCodecOf(framing.firstVideo.codec.kind)
  val container = spec.container.takeIf { streams.keepVideo }
  val video =
    resolveVideoCodec(spec, ask.device, grade.encodesHdr, ladder, hdrLadder, sourceCodec, container)
      ?: CodecChoice((if (grade.encodesHdr) hdrLadder else ladder).first(), null).takeIf { ask.writesNoFile }
      ?: return Phase.Refused(noEncoderFor(spec, ask, grade, ladder, hdrLadder, sourceCodec))
  val encoder = ask.device.encoderFor(video.codec)
  val copies = grade.path == ExportPath.Copy
  val requested = framing.requested
  val requestedSize = requested.size

  val ceiling =
    tightest(encoder?.maxSize, MAX_STILL_FRAME.takeIf { framing.framedByStill && spec.heightPx == null })
  val alignment = encoder?.sizeAlignment ?: SIZE_ALIGNMENT
  val floor = encoder?.minSize.takeIf { !copies }
  val between = requested.fittedBetween(floor, ceiling, alignment)
  val outputSize =
    when {
      copies -> requestedSize
      between != null -> between
      ask.writesNoFile -> requested.fittedTo(ceiling, alignment)
      else -> return Phase.Refused(noFrameFits(requestedSize, checkNotNull(floor), checkNotNull(ceiling)))
    }
  val overCeiling =
    !copies && ceiling != null && (requestedSize.width > ceiling.width || requestedSize.height > ceiling.height)
  val underFloor = floor != null && between != null && requestedSize.sitsUnder(floor, ceiling)
  val frameRate = resolveFrameRate(spec, framing.firstVideo.frameRate, encoder?.maxFrameRate.takeIf { !copies })
  val asked =
    if (copies || !streams.keepVideo) {
      null
    } else {
      when (val rate = spec.videoRate) {
        is VideoRate.Fixed -> rate.bitrate
        is VideoRate.Quality -> resolveVideoBitrate(rate.tier, video.codec, outputSize, frameRate)
        VideoRate.Auto -> resolveVideoBitrate(DEFAULT_QUALITY, video.codec, outputSize, frameRate)
      }
    }
  val maxBitrate = encoder?.maxBitrate?.takeIf { asked != null && asked.bitsPerSecond > it.bitsPerSecond }

  return Phase.Next(
    Encoding(
      video = video,
      encoder = encoder,
      ceiling = ceiling,
      overCeiling = overCeiling,
      outputSize = outputSize,
      bitrate = maxBitrate ?: asked,
      bitrateClamp = asked?.let { requested -> maxBitrate?.let { bitrateClamp(requested, it) } },
      keyFrameSpacing = if (copies || !streams.keepVideo) null else keyFrameIntervalOf(spec, frameRate),
      floor = floor,
      underFloor = underFloor,
      layoutFrame = ask.layoutSize ?: outputSize,
      target =
        LoweringTarget(
          outputSize = outputSize,
          capabilities = renderCapabilities(outputSize, grade.encodesHdr),
          frameRate = frameRate,
          hdrTransfer = grade.hdrTransfer.takeIf { grade.encodesHdr },
          previewClock = ask.previewClock,
        ),
    ),
  )
}

private fun noFrameFits(
  requested: Size,
  floor: Size,
  ceiling: Size,
): FilmstripError.UnsupportedResolution =
  FilmstripError.UnsupportedResolution(
    requested,
    ceiling,
    "The encoder takes no frame under ${floor.width}x${floor.height} or over ${ceiling.width}x${ceiling.height}, " +
      "and no frame shaped like ${requested.width}x${requested.height} sits between them.",
  )

private fun bitrateClamp(
  asked: Bitrate,
  ceiling: Bitrate,
): Concession {
  val exact = asked.toString() == ceiling.toString()
  val requested = if (exact) "${asked.bitsPerSecond} bps" else asked.toString()
  val resolved = if (exact) "${ceiling.bitsPerSecond} bps" else ceiling.toString()
  val message = "The encoder takes at most $resolved, so the bitrate is held there."
  return Concession(
    adjustment =
      Adjustment(
        kind = AdjustmentKind.BitrateClamped,
        requested = requested,
        resolved = resolved,
        message = message,
      ),
    strictRefusal = strictRefusal(AdjustmentKind.BitrateClamped, message),
  )
}

private const val SIZE_ALIGNMENT = 2

private fun noEncoderFor(
  spec: ExportSpec,
  ask: Ask,
  grade: Grade,
  ladder: List<VideoCodec>,
  hdrLadder: List<VideoCodec>,
  sourceCodec: VideoCodec?,
): FilmstripError {
  val container = spec.container
  val unfiltered = resolveVideoCodec(spec, ask.device, grade.encodesHdr, ladder, hdrLadder, sourceCodec)
  if (container == null || unfiltered == null) return FilmstripError.NoEncoder(spec.videoCodec, NO_ENCODER)
  val video = if (grade.encodesHdr) "HDR video" else "video"
  return FilmstripError.UnsupportedContainer(container, "$container carries no codec this device encodes $video with.")
}

private const val NO_ENCODER = "This device has no encoder for the requested codec."
