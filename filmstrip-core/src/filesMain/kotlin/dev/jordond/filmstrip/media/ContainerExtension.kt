package dev.jordond.filmstrip.media

import dev.jordond.filmstrip.InternalFilmstripApi
import dev.jordond.filmstrip.export.EXTENSION_3GP
import dev.jordond.filmstrip.export.EXTENSION_M4A
import dev.jordond.filmstrip.export.EXTENSION_MOV
import dev.jordond.filmstrip.export.EXTENSION_MP4

/**
 * The extension a buffer whose container nothing could name is written under.
 *
 * A buffer with no `ftyp` and no other magic [containerExtensionOf] knows is most often a QuickTime file, which
 * predates that box. AVFoundation reads the QuickTime and MPEG-4 family under any name in that family. The retriever,
 * media3 and ffmpeg all sniff, so the name costs them nothing whatever the buffer holds, though the Android retriever
 * refuses a QuickTime file with no `ftyp` under any name.
 */
@InternalFilmstripApi
public const val NEUTRAL_CONTAINER_EXTENSION: String = "mov"

/**
 * The file extension [bytes] are written under so a platform reader can open them.
 *
 * [hint] wins when there is one. Otherwise the leading `ftyp` box answers, major brand first and then the compatible
 * brands in order. The first of `qt  `, `M4A ` or a `3gp` brand decides, and an `ftyp` holding none of those is an mp4.
 * Without an `ftyp` box the leading bytes answer for WAV, AVI, CAF, AIFF, FLAC, Ogg, MP3, ADTS AAC and an MPEG
 * transport stream in 188 or 192 byte packets, since AVFoundation goes by the name and reads each of those only under
 * its own. Anything else is [NEUTRAL_CONTAINER_EXTENSION].
 *
 * The box's own length is only trusted up to the end of [bytes], and at most [MAX_FTYP_BRANDS] brands are read. Reading
 * the leading bytes looks at fixed offsets only, and a buffer too short to reach one does not match.
 *
 * @param bytes The encoded media, container and all.
 * @param hint What the caller said [bytes] holds, if it said.
 * @return The extension, without a leading dot.
 */
@InternalFilmstripApi
public fun containerExtensionOf(
  bytes: ByteArray,
  hint: FormatHint? = null,
): String =
  when (hint) {
    FormatHint.Mp4 -> EXTENSION_MP4
    FormatHint.Mov -> EXTENSION_MOV
    FormatHint.M4a -> EXTENSION_M4A
    FormatHint.ThreeGp -> EXTENSION_3GP
    null -> extensionFromFtyp(bytes) ?: extensionFromMagic(bytes) ?: NEUTRAL_CONTAINER_EXTENSION
  }

internal const val MAX_FTYP_BRANDS = 64

private fun extensionFromFtyp(bytes: ByteArray): String? {
  val end = ftypEndOf(bytes) ?: return null

  brandOffsets(end).forEach { offset ->
    brandExtensionAt(bytes, offset)?.let { return it }
  }
  return EXTENSION_MP4
}

private fun ftypEndOf(bytes: ByteArray): Int? {
  if (bytes.size < MAJOR_BRAND_OFFSET + BRAND_BYTES) return null
  if (!FTYP.indices.all { bytes[FTYP_OFFSET + it] == FTYP[it] }) return null

  val declared = (0 until FTYP_OFFSET).fold(0L) { length, index -> (length shl 8) or (bytes[index].toLong() and 0xFF) }
  return when {
    declared == 0L -> bytes.size
    declared < MAJOR_BRAND_OFFSET + BRAND_BYTES -> null
    else -> minOf(declared, bytes.size.toLong()).toInt()
  }
}

private fun brandOffsets(end: Int): Sequence<Int> =
  sequenceOf(MAJOR_BRAND_OFFSET) +
    (COMPATIBLE_BRANDS_OFFSET..end - BRAND_BYTES step BRAND_BYTES)
      .asSequence()
      .take(MAX_FTYP_BRANDS - 1)

private fun brandExtensionAt(
  bytes: ByteArray,
  offset: Int,
): String? =
  when {
    brandMatches(bytes, offset, BRAND_QT) -> EXTENSION_MOV
    brandMatches(bytes, offset, BRAND_M4A) -> EXTENSION_M4A
    brandMatches(bytes, offset, BRAND_3GP_PREFIX) -> EXTENSION_3GP
    else -> null
  }

private fun brandMatches(
  bytes: ByteArray,
  offset: Int,
  brand: ByteArray,
): Boolean = brand.indices.all { bytes[offset + it] == brand[it] }

private fun extensionFromMagic(bytes: ByteArray): String? =
  when {
    tagAt(bytes, 0, "RIFF") && tagAt(bytes, FORM_TYPE_OFFSET, "WAVE") -> "wav"
    tagAt(bytes, 0, "RIFF") && tagAt(bytes, FORM_TYPE_OFFSET, "AVI ") -> "avi"
    tagAt(bytes, 0, "FORM") && tagAt(bytes, FORM_TYPE_OFFSET, "AIFF") -> "aiff"
    tagAt(bytes, 0, "FORM") && tagAt(bytes, FORM_TYPE_OFFSET, "AIFC") -> "aiff"
    tagAt(bytes, 0, "caff") -> "caf"
    tagAt(bytes, 0, "fLaC") -> "flac"
    tagAt(bytes, 0, "OggS") -> "ogg"
    tagAt(bytes, 0, "ID3") -> "mp3"
    isAdtsHeader(bytes) -> "aac"
    isMpegAudioHeader(bytes) -> "mp3"
    isTransportStream(bytes) -> "ts"
    else -> null
  }

private fun tagAt(
  bytes: ByteArray,
  offset: Int,
  tag: String,
): Boolean = bytes.size >= offset + tag.length && tag.indices.all { bytes[offset + it].toInt() == tag[it].code }

private fun unsignedAt(
  bytes: ByteArray,
  offset: Int,
): Int = bytes[offset].toInt() and 0xFF

private fun isAdtsHeader(bytes: ByteArray): Boolean =
  bytes.size >= ADTS_HEADER_BYTES &&
    unsignedAt(bytes, 0) == 0xFF &&
    unsignedAt(bytes, 1) and 0xF6 == 0xF0 &&
    (unsignedAt(bytes, 2) shr 2) and 0xF <= ADTS_MAX_SAMPLE_RATE_INDEX

private fun isMpegAudioHeader(bytes: ByteArray): Boolean {
  if (bytes.size < MPEG_AUDIO_HEADER_BYTES) return false
  if (unsignedAt(bytes, 0) != 0xFF || unsignedAt(bytes, 1) and 0xE0 != 0xE0) return false
  val version = (unsignedAt(bytes, 1) shr 3) and 0x3
  val layer = (unsignedAt(bytes, 1) shr 1) and 0x3
  val bitrate = unsignedAt(bytes, 2) shr 4
  val sampleRate = (unsignedAt(bytes, 2) shr 2) and 0x3
  return version != 1 && layer != 0 && bitrate != 0xF && sampleRate != 0x3
}

internal fun isTransportStream(bytes: ByteArray): Boolean =
  hasTwoSyncs(bytes, first = 0, packetBytes = TS_PACKET_BYTES) ||
    hasTwoSyncs(bytes, first = M2TS_TIMESTAMP_BYTES, packetBytes = TS_PACKET_BYTES + M2TS_TIMESTAMP_BYTES)

private fun hasTwoSyncs(
  bytes: ByteArray,
  first: Int,
  packetBytes: Int,
): Boolean =
  bytes.size > first + packetBytes &&
    unsignedAt(bytes, first) == TS_SYNC &&
    unsignedAt(bytes, first + packetBytes) == TS_SYNC

private const val FTYP_OFFSET = 4
private const val MAJOR_BRAND_OFFSET = 8
private const val COMPATIBLE_BRANDS_OFFSET = 16
private const val BRAND_BYTES = 4

private const val FORM_TYPE_OFFSET = 8
private const val ADTS_HEADER_BYTES = 3
private const val ADTS_MAX_SAMPLE_RATE_INDEX = 12
private const val MPEG_AUDIO_HEADER_BYTES = 3
private const val TS_PACKET_BYTES = 188
private const val M2TS_TIMESTAMP_BYTES = 4
private const val TS_SYNC = 0x47

private val FTYP = "ftyp".encodeToByteArray()
private val BRAND_QT = "qt  ".encodeToByteArray()
private val BRAND_M4A = "M4A ".encodeToByteArray()
private val BRAND_3GP_PREFIX = "3gp".encodeToByteArray()
