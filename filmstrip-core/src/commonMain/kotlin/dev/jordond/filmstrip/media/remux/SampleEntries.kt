package dev.jordond.filmstrip.media.remux

import kotlinx.io.Buffer
import kotlinx.io.readByteArray

private const val AVC = "V_MPEG4/ISO/AVC"
private const val HEVC = "V_MPEGH/ISO/HEVC"
private const val AV1 = "V_AV1"
private const val VP9 = "V_VP9"
private const val VP8 = "V_VP8"
private const val MPEG4_PART2 = "V_MPEG4/ISO/"
private const val OTI_MPEG4_VISUAL = 0x20
private const val OTI_AAC = 0x40
private const val OTI_PRIVATE_AUDIO = 0xDD
private const val STREAM_VISUAL = 0x11
private const val STREAM_AUDIO = 0x15
private const val OPUS_HEAD = "OpusHead"
private const val MAX_AVC_SPS = 31
private const val MAX_AVC_PPS = 255
private const val MAX_SAMPLE_RATE = 0xFFFFFFFFL
private const val BOXED_RATE_FIELD = 48_000L
internal const val OPUS_RATE = 48_000L
private const val OPUS_HEAD_BYTES = 19
internal const val MAX_SET_BYTES = 0xFFFF
internal const val MAX_SET_COUNT = 0xFFFF
private const val FLAC_MARKER = "fLaC"

private val KNOWN_FOURCCS = setOf("alac", "samr", "sawb", "ulaw", "alaw", "ima4", "lpcm", "sowt", "twos", "raw ")

internal fun sampleEntryOf(
  track: RemuxTrack,
  head: ByteArray?,
): ByteArray =
  when (track.kind) {
    RemuxKind.Video -> videoEntryOf(track, head)
    RemuxKind.Audio -> audioEntryOf(track, head)
  }

private fun videoEntryOf(
  track: RemuxTrack,
  head: ByteArray?,
): ByteArray {
  val id = track.codecId
  return when {
    id == AVC -> {
      visualEntry("avc1", track) { box("avcC") { write(avcConfigOf(track)) } }
    }
    id == HEVC -> {
      visualEntry("hvc1", track) { box("hvcC") { write(hevcConfigOf(track)) } }
    }
    id == AV1 -> {
      if (track.codecPrivate.isEmpty()) malformedRemux("an AV1 track with no CodecPrivate")
      visualEntry("av01", track) { box("av1C") { write(track.codecPrivate) } }
    }
    id == VP9 -> {
      val config = head?.let { vp9ConfigOf(it) } ?: malformedRemux("a VP9 stream with no key frame header")
      visualEntry("vp09", track) {
        vpcC(track, config.profile, config.bitDepth, config.chromaSubsampling, config.isFullRange)
      }
    }
    id == VP8 -> {
      visualEntry("vp08", track) { vpcC(track, 0, 8, 1, false) }
    }
    id.startsWith(MPEG4_PART2) -> {
      val config = track.codecPrivate
      visualEntry("mp4v", track) {
        fullBox("esds", 0, 0) { write(elementaryStreamOf(OTI_MPEG4_VISUAL, STREAM_VISUAL, config)) }
      }
    }
    else -> {
      refuseRemux("Apple's remux has no sample entry for $id")
    }
  }
}

private fun Buffer.entryHeader() {
  zeros(6)
  writeShort(1)
}

private fun visualEntry(
  fourcc: String,
  track: RemuxTrack,
  config: Buffer.() -> Unit,
): ByteArray {
  val video = checkNotNull(track.video)
  return boxOf(fourcc) {
    entryHeader()
    zeros(16)
    writeShort(video.pixelWidth.toShort())
    writeShort(video.pixelHeight.toShort())
    writeInt(0x00480000)
    writeInt(0x00480000)
    writeInt(0)
    writeShort(1)
    zeros(32)
    writeShort(0x18)
    writeShort(-1)
    config()
    video.colour?.let { colr(it) }
    pixelAspect(video)?.let { (horizontal, vertical) ->
      box("pasp") {
        writeInt(horizontal)
        writeInt(vertical)
      }
    }
  }
}

private fun Buffer.colr(colour: RemuxColour) {
  if (colour.matrix == null && colour.transfer == null && colour.primaries == null && colour.isFullRange == null) return
  box("colr") {
    write("nclx".encodeToByteArray())
    writeShort((colour.primaries ?: UNSPECIFIED).toShort())
    writeShort((colour.transfer ?: UNSPECIFIED).toShort())
    writeShort((colour.matrix ?: UNSPECIFIED).toShort())
    writeByte(if (colour.isFullRange == true) 0x80.toByte() else 0)
  }
}

private const val UNSPECIFIED = 2

private fun pixelAspect(video: RemuxVideo): Pair<Int, Int>? {
  val horizontal = video.displayWidth.toLong() * video.pixelHeight
  val vertical = video.displayHeight.toLong() * video.pixelWidth
  val divisor = gcd(horizontal, vertical)
  if (horizontal == vertical || divisor == 0L) return null
  val reducedHorizontal = horizontal / divisor
  val reducedVertical = vertical / divisor
  if (reducedHorizontal > Int.MAX_VALUE || reducedVertical > Int.MAX_VALUE) return null
  return reducedHorizontal.toInt() to reducedVertical.toInt()
}

private fun gcd(
  first: Long,
  second: Long,
): Long = if (second == 0L) first else gcd(second, first % second)

private fun Buffer.vpcC(
  track: RemuxTrack,
  profile: Int,
  bitDepth: Int,
  chroma: Int,
  headerRange: Boolean,
) {
  val video = checkNotNull(track.video)
  val colour = video.colour
  val range = colour?.isFullRange ?: headerRange
  fullBox("vpcC", 1, 0) {
    writeByte(profile.toByte())
    writeByte(vp9LevelOf(video.pixelWidth, video.pixelHeight).toByte())
    writeByte(((bitDepth shl 4) or (chroma shl 1) or if (range) 1 else 0).toByte())
    writeByte((colour?.primaries ?: UNSPECIFIED).toByte())
    writeByte((colour?.transfer ?: UNSPECIFIED).toByte())
    writeByte((colour?.matrix ?: UNSPECIFIED).toByte())
    writeShort(0)
  }
}

private fun avcConfigOf(track: RemuxTrack): ByteArray {
  if (track.codecPrivate.isNotEmpty()) return track.codecPrivate
  val sets = track.parameterSets
  val sps = sets.filter { it[0].toInt() and 0x1F == 7 }
  val pps = sets.filter { it[0].toInt() and 0x1F == 8 }
  if (sps.isEmpty() || pps.isEmpty()) malformedRemux("an H.264 stream without its parameter sets")
  if (sps.size > MAX_AVC_SPS) malformedRemux("more than $MAX_AVC_SPS H.264 SPS")
  if (pps.size > MAX_AVC_PPS) malformedRemux("more than $MAX_AVC_PPS H.264 PPS")
  if (sps.any { it.size > MAX_SET_BYTES }) malformedRemux("an H.264 SPS past $MAX_SET_BYTES bytes")
  if (pps.any { it.size > MAX_SET_BYTES }) malformedRemux("an H.264 PPS past $MAX_SET_BYTES bytes")
  val out = Buffer()
  out.writeByte(1)
  out.writeByte(sps[0][1])
  out.writeByte(sps[0][2])
  out.writeByte(sps[0][3])
  out.writeByte(0xFF.toByte())
  out.writeByte((0xE0 or sps.size).toByte())
  sps.forEach {
    out.writeShort(it.size.toShort())
    out.write(it)
  }
  out.writeByte(pps.size.toByte())
  pps.forEach {
    out.writeShort(it.size.toShort())
    out.write(it)
  }
  val format = avcFormat(sps[0])
  if (format != null && format.profile in HIGH_PROFILES) {
    out.writeByte((0xFC or format.chroma).toByte())
    out.writeByte((0xF8 or (format.lumaDepth - 8)).toByte())
    out.writeByte((0xF8 or (format.chromaDepth - 8)).toByte())
    out.writeByte(0)
  }
  return out.readByteArray()
}

private fun audioEntryOf(
  track: RemuxTrack,
  head: ByteArray?,
): ByteArray {
  val audio = checkNotNull(track.audio)
  val id = track.codecId
  return when {
    id.startsWith("A_AAC") -> {
      audioEntry("mp4a", audio, 16) {
        fullBox("esds", 0, 0) { write(elementaryStreamOf(OTI_AAC, STREAM_AUDIO, track.codecPrivate)) }
      }
    }
    id == "A_MPEG/L3" -> {
      audioEntry(".mp3", audio, 16) {}
    }
    id == "A_AC3" -> {
      audioEntry("ac-3", audio, 16) { box("dac3") { write(dac3Of(head ?: track.codecPrivate)) } }
    }
    id == "A_EAC3" -> {
      audioEntry("ec-3", audio, 16) { box("dec3") { write(dec3Of(head ?: track.codecPrivate)) } }
    }
    id == "A_OPUS" -> {
      audioEntry("Opus", audio, 16) { box("dOps") { write(opusConfigOf(track, audio)) } }
    }
    id == "A_FLAC" -> {
      flacEntry(track, audio)
    }
    id.startsWith("A_PCM/") -> {
      pcmEntry(id, audio)
    }
    else -> {
      placeholderEntry(track, audio)
    }
  }
}

private fun audioEntry(
  fourcc: String,
  audio: RemuxAudio,
  sampleSize: Int,
  rateBox: Boolean = false,
  config: Buffer.() -> Unit,
): ByteArray =
  boxOf(fourcc) {
    val rate = audio.sampleRate.toLong()
    if (rate > MAX_SAMPLE_RATE) malformedRemux("a sample rate of $rate")
    val boxed = rateBox && rate > 0xFFFF
    entryHeader()
    if (boxed) {
      writeShort(1)
      zeros(6)
    } else {
      zeros(8)
    }
    writeShort(audio.channels.toShort())
    writeShort(sampleSize.toShort())
    writeInt(0)
    writeInt(
      if (rate <= 0xFFFF) {
        (rate shl 16).toInt()
      } else if (boxed) {
        (BOXED_RATE_FIELD shl 16).toInt()
      } else {
        0
      },
    )
    if (boxed) fullBox("srat", 0, 0) { writeInt(rate.toInt()) }
    config()
  }

internal fun opusPreSkipOf(private: ByteArray): Int? =
  if (hasOpusHead(private)) (private[10].toInt() and 0xFF) or ((private[11].toInt() and 0xFF) shl 8) else null

private fun hasOpusHead(private: ByteArray): Boolean =
  private.size >= OPUS_HEAD_BYTES && private.copyOfRange(0, 8).decodeToString() == OPUS_HEAD

private fun opusConfigOf(
  track: RemuxTrack,
  audio: RemuxAudio,
): ByteArray {
  val private = track.codecPrivate
  val hasHead = hasOpusHead(private)
  val preSkip = opusPreSkipOf(private) ?: nanosToTicks(track.codecDelayNanos, OPUS_RATE).toInt()
  val out = Buffer()
  out.writeByte(0)
  out.writeByte(audio.channels.toByte())
  out.writeShort(preSkip.toShort())
  out.writeInt(audio.sampleRate.toInt())
  if (hasHead) {
    out.writeByte(private[17])
    out.writeByte(private[16])
    out.writeByte(private[18])
    if (private[18].toInt() != 0) out.write(private, 19, private.size)
  } else {
    out.writeShort(0)
    out.writeByte(0)
  }
  return out.readByteArray()
}

private fun flacEntry(
  track: RemuxTrack,
  audio: RemuxAudio,
): ByteArray {
  val private = track.codecPrivate
  val blocks =
    if (private.size >= 4 &&
      private.copyOfRange(0, 4).decodeToString() == FLAC_MARKER
    ) {
      private.copyOfRange(4, private.size)
    } else {
      private
    }
  if (blocks.isEmpty()) malformedRemux("a FLAC track with no CodecPrivate")
  return audioEntry("fLaC", audio, audio.bitDepth ?: 16) { fullBox("dfLa", 0, 0) { write(blocks) } }
}

private fun pcmEntry(
  id: String,
  audio: RemuxAudio,
): ByteArray {
  val depth = audio.bitDepth ?: malformedRemux("a PCM track with no BitDepth")
  val isFloat = id == "A_PCM/FLOAT/IEEE"
  val isLittle = id != "A_PCM/INT/BIG"
  return audioEntry(if (isFloat) "fpcm" else "ipcm", audio, depth, rateBox = true) {
    fullBox("pcmC", 0, 0) {
      writeByte(if (isLittle) 1 else 0)
      writeByte(depth.toByte())
    }
  }
}

private fun placeholderEntry(
  track: RemuxTrack,
  audio: RemuxAudio,
): ByteArray =
  audioEntry(placeholderFourcc(track.codecId), audio, 16) {
    fullBox("esds", 0, 0) { write(elementaryStreamOf(OTI_PRIVATE_AUDIO, STREAM_AUDIO, track.codecPrivate)) }
  }

internal fun placeholderFourcc(codecId: String): String {
  val letters =
    codecId
      .removePrefix("A_")
      .lowercase()
      .filter { it in 'a'..'z' || it in '0'..'9' }
      .take(4)
      .padEnd(4, '_')
  return if (letters in KNOWN_FOURCCS) letters.take(3) + "_" else letters
}

private fun Buffer.descriptor(
  tag: Int,
  body: Buffer.() -> Unit,
) {
  val inner = Buffer().apply(body)
  writeByte(tag.toByte())
  val length = inner.size.toInt()
  writeByte((0x80 or (length shr 21)).toByte())
  writeByte((0x80 or ((length shr 14) and 0x7F)).toByte())
  writeByte((0x80 or ((length shr 7) and 0x7F)).toByte())
  writeByte((length and 0x7F).toByte())
  write(inner, inner.size)
}

private fun elementaryStreamOf(
  objectType: Int,
  streamType: Int,
  config: ByteArray,
): ByteArray {
  val out = Buffer()
  out.descriptor(3) {
    writeShort(0)
    writeByte(0)
    descriptor(4) {
      writeByte(objectType.toByte())
      writeByte(streamType.toByte())
      zeros(3)
      writeInt(0)
      writeInt(0)
      descriptor(5) { write(config) }
    }
    descriptor(6) { writeByte(2) }
  }
  return out.readByteArray()
}
