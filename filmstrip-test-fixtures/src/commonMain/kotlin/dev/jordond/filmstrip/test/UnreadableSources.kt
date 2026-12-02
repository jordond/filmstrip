package dev.jordond.filmstrip.test

import dev.jordond.filmstrip.internal.missingVideoDecoder
import dev.jordond.filmstrip.internal.sampleTableOverrunOf
import dev.jordond.filmstrip.internal.truncatedSource
import dev.jordond.filmstrip.internal.undecodableSource
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.media.describe
import kotlin.random.Random

public enum class UnreadableCase {
  TruncatedMdat,

  GarbledMdat,

  UnknownCodec,

  NoMoov,

  ZeroBytes,

  NotVideo,

  Missing,
  ;

  public fun bytesFrom(mp4: ByteArray): ByteArray? =
    when (this) {
      TruncatedMdat -> {
        val mdat = topLevelBoxes(mp4).single { it.type == "mdat" }
        mp4.copyOfRange(0, mdat.payloadStart + (mdat.end - mdat.payloadStart) / 2)
      }
      GarbledMdat -> {
        val mdat = topLevelBoxes(mp4).single { it.type == "mdat" }
        val noise = Random(NOISE_SEED)
        mp4.copyOf().also { garbled ->
          (mdat.payloadStart until mdat.end).forEach {
            garbled[it] =
              noise.nextBits(8).toByte()
          }
        }
      }
      UnknownCodec -> {
        withVideoCodec(mp4, UNKNOWN_CODEC)
      }
      NoMoov -> {
        val moov = topLevelBoxes(mp4).single { it.type == "moov" }
        mp4.copyOfRange(0, moov.start) + mp4.copyOfRange(moov.end, mp4.size)
      }
      ZeroBytes -> {
        ByteArray(0)
      }
      NotVideo -> {
        ByteArray(TEXT_BYTES) { TEXT[it % TEXT.length].code.toByte() }
      }
      Missing -> {
        null
      }
    }

  public suspend fun refusalAt(
    source: MediaSource,
    bytes: ByteArray?,
  ): String? {
    if (this == GarbledMdat) return undecodableSource(source.describe()).message
    if (this == UnknownCodec) return missingVideoDecoder(UNKNOWN_CODEC).message
    if (this != TruncatedMdat || bytes == null) return null
    val missing =
      checkNotNull(sampleTableOverrunOf(bytes.size.toLong()) { start, count -> bytes.rangeOf(start, count) }) {
        "The truncated file is missing nothing by its sample table."
      }
    return truncatedSource(source.describe(), missing).message
  }
}

public fun withVideoCodec(
  mp4: ByteArray,
  fourCharacterCode: String,
): ByteArray {
  require(fourCharacterCode.length == FOUR_CC) { "expected four characters, got $fourCharacterCode" }
  val entry =
    mp4.indices
      .filter { mp4.typeAt(it) == "stsd" }
      .map { it + STSD_TO_ENTRY_TYPE }
      .first { mp4.typeAt(it) in VIDEO_SAMPLE_ENTRIES }
  return mp4.copyOf().also { renamed ->
    fourCharacterCode.forEachIndexed { i, char -> renamed[entry + i] = char.code.toByte() }
  }
}

private fun ByteArray.typeAt(at: Int): String? =
  if (at + FOUR_CC > size) null else (at until at + FOUR_CC).map { this[it].toInt().toChar() }.joinToString("")

private fun ByteArray.rangeOf(
  start: Long,
  count: Int,
): ByteArray = copyOfRange(start.toInt(), minOf(size, start.toInt() + count))

private class Box(
  val type: String,
  val start: Int,
  val payloadStart: Int,
  val end: Int,
)

private fun topLevelBoxes(mp4: ByteArray): List<Box> {
  val boxes = mutableListOf<Box>()
  var at = 0
  while (at + HEADER <= mp4.size) {
    val size = mp4.uint32At(at)
    val type = (4 until HEADER).map { mp4[at + it].toInt().toChar() }.joinToString("")
    val (length, header) =
      when (size) {
        0L -> (mp4.size - at).toLong() to HEADER
        1L -> (mp4.uint32At(at + HEADER) shl 32 or mp4.uint32At(at + HEADER + 4)) to HEADER + 8
        else -> size to HEADER
      }
    boxes += Box(type, at, at + header, at + length.toInt())
    at += length.toInt()
  }
  check(boxes.indexOfFirst { it.type == "moov" } in 0 until boxes.indexOfFirst { it.type == "mdat" }) {
    "expected a moov before the mdat, read ${boxes.map { it.type }}"
  }
  return boxes
}

private fun ByteArray.uint32At(at: Int): Long =
  (0 until 4).fold(0L) { value, i ->
    value shl 8 or
      (this[at + i].toLong() and 0xFF)
  }

private const val HEADER = 8
private const val FOUR_CC = 4

private const val STSD_TO_ENTRY_TYPE = 16
private const val UNKNOWN_CODEC = "zzzz"
private val VIDEO_SAMPLE_ENTRIES = setOf("avc1", "avc3", "hvc1", "hev1")
private const val NOISE_SEED = 7
private const val TEXT_BYTES = 1024
private const val TEXT = "not a video, just some text. "
