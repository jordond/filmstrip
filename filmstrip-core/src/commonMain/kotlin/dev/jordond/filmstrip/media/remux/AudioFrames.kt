package dev.jordond.filmstrip.media.remux

internal class AudioFrame(
  val offset: Int,
  val length: Int,
  val samples: Int,
)

internal class AudioFrames(
  val sampleRate: Int,
  val channels: Int,
  val config: ByteArray,
  val frames: List<AudioFrame>,
)

private val ADTS_RATES =
  intArrayOf(96000, 88200, 64000, 48000, 44100, 32000, 24000, 22050, 16000, 12000, 11025, 8000, 7350)
private val ADTS_CHANNELS = intArrayOf(0, 1, 2, 3, 4, 5, 6, 8)

private const val AAC_SAMPLES = 1024
private const val AC3_SAMPLES = 1536
private val AC3_BITRATES =
  intArrayOf(32, 40, 48, 56, 64, 80, 96, 112, 128, 160, 192, 224, 256, 320, 384, 448, 512, 576, 640)
private val AC3_RATES = intArrayOf(48000, 44100, 32000)
private val AC3_CHANNELS = intArrayOf(2, 1, 2, 3, 3, 4, 4, 5)
private val EAC3_BLOCKS = intArrayOf(1, 2, 3, 6)
private val EAC3_HALF_RATES = intArrayOf(24000, 22050, 16000)
private val MP3_BITRATES_V1 = intArrayOf(0, 32, 40, 48, 56, 64, 80, 96, 112, 128, 160, 192, 224, 256, 320)
private val MP3_BITRATES_V2 = intArrayOf(0, 8, 16, 24, 32, 40, 48, 56, 64, 80, 96, 112, 128, 144, 160)
private val MP3_RATES_V1 = intArrayOf(44100, 48000, 32000)

private fun ArrayList<AudioFrame>.addChecked(frame: AudioFrame) {
  if (size >= MAX_FRAMES_PER_PES) malformedRemux("more than $MAX_FRAMES_PER_PES audio frames in one PES")
  add(frame)
}

private fun ByteArray.u(at: Int): Int = this[at].toInt() and 0xFF

internal fun adtsFrames(data: ByteArray): AudioFrames? {
  val frames = ArrayList<AudioFrame>()
  var config: ByteArray? = null
  var rate = 0
  var channels = 0
  var at = 0
  while (at + 7 <= data.size) {
    if (data.u(at) != 0xFF || (data.u(at + 1) and 0xF6) != 0xF0) {
      at++
      continue
    }
    val header = if ((data.u(at + 1) and 1) == 1) 7 else 9
    val length = ((data.u(at + 3) and 3) shl 11) or (data.u(at + 4) shl 3) or (data.u(at + 5) shr 5)
    val rateIndex = (data.u(at + 2) shr 2) and 0xF
    val layout = ((data.u(at + 2) and 1) shl 2) or (data.u(at + 3) shr 6)
    if (length < header || rateIndex >= ADTS_RATES.size || layout !in ADTS_CHANNELS.indices) {
      at++
      continue
    }
    if (at + length > data.size) break
    if (config == null) {
      val objectType = (data.u(at + 2) shr 6) + 1
      config =
        byteArrayOf(
          ((objectType shl 3) or (rateIndex shr 1)).toByte(),
          (((rateIndex and 1) shl 7) or (layout shl 3)).toByte(),
        )
      rate = ADTS_RATES[rateIndex]
      channels = ADTS_CHANNELS[layout]
    }
    frames.addChecked(AudioFrame(at + header, length - header, AAC_SAMPLES))
    at += length
  }
  return config?.let { AudioFrames(rate, channels, it, frames) }
}

internal fun ac3Frames(
  data: ByteArray,
  enhanced: Boolean,
): AudioFrames? {
  val frames = ArrayList<AudioFrame>()
  var config: ByteArray? = null
  var rate = 0
  var channels = 0
  var at = 0
  while (at + 8 <= data.size) {
    if (data.u(at) != 0x0B || data.u(at + 1) != 0x77) {
      at++
      continue
    }
    val frame = if (enhanced) eac3Frame(data, at) else ac3Frame(data, at)
    if (frame == null) {
      at++
      continue
    }
    if (at + frame.length > data.size) break
    if (config == null) {
      config = data.copyOfRange(at, at + 8)
      rate = frame.rate
      channels = frame.channels
    }
    frames.addChecked(AudioFrame(at, frame.length, frame.samples))
    at += frame.length
  }
  return config?.let { AudioFrames(rate, channels, it, frames) }
}

internal class SyncFrame(
  val length: Int,
  val samples: Int,
  val rate: Int,
  val channels: Int,
  val lfe: Int,
)

internal fun ac3Frame(
  data: ByteArray,
  at: Int,
): SyncFrame? {
  val fscod = data.u(at + 4) shr 6
  val sizeCode = data.u(at + 4) and 0x3F
  val acmod = data.u(at + 6) shr 5
  if (fscod == 3 || sizeCode >= 38) return null
  val bitrate = AC3_BITRATES[sizeCode shr 1]
  val length =
    when (fscod) {
      0 -> bitrate * 4
      2 -> bitrate * 6
      else -> bitrate * 1000 * 1536 / (44100 * 16) * 2 + (sizeCode and 1) * 2
    }
  var position = 3
  if ((acmod and 1) != 0 && acmod != 1) position += 2
  if ((acmod and 4) != 0) position += 2
  if (acmod == 2) position += 2
  val word = (data.u(at + 6) shl 8) or data.u(at + 7)
  val lfe = (word shr (15 - position)) and 1
  return SyncFrame(length, AC3_SAMPLES, AC3_RATES[fscod], AC3_CHANNELS[acmod] + lfe, lfe)
}

internal fun eac3Frame(
  data: ByteArray,
  at: Int,
): SyncFrame? {
  val length = ((((data.u(at + 2) and 7) shl 8) or data.u(at + 3)) + 1) * 2
  val fscod = data.u(at + 4) shr 6
  val half = fscod == 3
  val code2 = (data.u(at + 4) shr 4) and 3
  if (half && code2 == 3) return null
  val blocks = if (half) 6 else EAC3_BLOCKS[(data.u(at + 4) shr 4) and 3]
  val acmod = (data.u(at + 4) shr 1) and 7
  val lfe = data.u(at + 4) and 1
  val rate = if (half) EAC3_HALF_RATES[code2] else AC3_RATES[fscod]
  return SyncFrame(length, blocks * 256, rate, AC3_CHANNELS[acmod] + lfe, lfe)
}

internal fun mp3Frames(data: ByteArray): AudioFrames? {
  val frames = ArrayList<AudioFrame>()
  var rate = 0
  var channels = 0
  var at = 0
  while (at + 4 <= data.size) {
    if (data.u(at) != 0xFF || (data.u(at + 1) and 0xE0) != 0xE0) {
      at++
      continue
    }
    val version = (data.u(at + 1) shr 3) and 3
    val layer = (data.u(at + 1) shr 1) and 3
    val bitrateIndex = data.u(at + 2) shr 4
    val rateIndex = (data.u(at + 2) shr 2) and 3
    if (version == 1 || layer == 0 || bitrateIndex == 0 || bitrateIndex == 15 || rateIndex == 3) {
      at++
      continue
    }
    if (layer != 1) refuseRemux("Apple's remux reads MPEG audio layer III only")
    val mpeg1 = version == 3
    val kbps = (if (mpeg1) MP3_BITRATES_V1 else MP3_BITRATES_V2)[bitrateIndex]
    val sampleRate =
      MP3_RATES_V1[rateIndex] shr (
        if (mpeg1) {
          0
        } else if (version == 2) {
          1
        } else {
          2
        }
      )
    val padding = (data.u(at + 2) shr 1) and 1
    val length = (if (mpeg1) 144 else 72) * kbps * 1000 / sampleRate + padding
    if (at + length > data.size) break
    if (frames.isEmpty()) {
      rate = sampleRate
      channels = if ((data.u(at + 3) shr 6) == 3) 1 else 2
    }
    frames.addChecked(AudioFrame(at, length, if (mpeg1) 1152 else 576))
    at += length
  }
  return if (frames.isEmpty()) null else AudioFrames(rate, channels, ByteArray(0), frames)
}
