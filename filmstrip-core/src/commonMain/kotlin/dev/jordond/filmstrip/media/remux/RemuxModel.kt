package dev.jordond.filmstrip.media.remux

import kotlinx.io.Source

internal const val MAX_TRACKS: Int = 64

internal const val MAX_CODEC_PRIVATE: Int = 1 shl 20

internal const val MAX_FRAME_BYTES: Long = 256L shl 20

internal const val MAX_PICTURE_SIDE: Long = 0xFFFF

internal const val MAX_TABLE_BYTES: Long = 256L shl 20

internal const val LONG_BYTES: Long = 8

internal const val SAMPLE_LISTS: Long = 7

internal const val LIST_GROWTH: Long = 2

internal const val TIMING_ARRAYS: Long = 5

internal const val BOX_BYTES_PER_SAMPLE: Long = 44

internal const val TABLE_BYTES_PER_SAMPLE: Long =
  LONG_BYTES * (SAMPLE_LISTS * LIST_GROWTH + TIMING_ARRAYS) + BOX_BYTES_PER_SAMPLE

internal const val MAX_SAMPLES: Long = MAX_TABLE_BYTES / TABLE_BYTES_PER_SAMPLE

internal const val MAX_FRAMES_PER_PES: Int = 4096

internal const val MAX_AUDIO_PES_BYTES: Long = 1L shl 20

internal enum class RemuxKind { Video, Audio }

internal class RemuxColour(
  val matrix: Int?,
  val transfer: Int?,
  val primaries: Int?,
  val isFullRange: Boolean?,
  val bitsPerChannel: Int?,
)

internal class RemuxVideo(
  val pixelWidth: Int,
  val pixelHeight: Int,
  val displayWidth: Int,
  val displayHeight: Int,
  val colour: RemuxColour?,
  val rollDegrees: Double?,
)

internal class RemuxAudio(
  val sampleRate: Double,
  val channels: Int,
  val bitDepth: Int?,
)

internal class RemuxTrack(
  val number: Long,
  val kind: RemuxKind,
  val codecId: String,
  val codecPrivate: ByteArray,
  val codecDelayNanos: Long,
  val isDefault: Boolean,
  val language: String?,
  val timescale: Long,
  val defaultDuration: Long?,
  val video: RemuxVideo?,
  val audio: RemuxAudio?,
  val headerStrip: ByteArray,
  val parameterSets: List<ByteArray> = emptyList(),
)

internal class RemuxPacket(
  val track: Int,
  val pts: Long,
  val duration: Long?,
  val isKey: Boolean,
  val prefix: ByteArray,
  val payloadSize: Long,
  val discardPaddingNanos: Long,
  val dts: Long? = null,
  val head: ByteArray? = null,
) {
  val size: Long get() = prefix.size + payloadSize
}

internal interface RemuxSink {
  suspend fun tracks(tracks: List<RemuxTrack>)

  suspend fun packet(
    packet: RemuxPacket,
    payload: Source?,
  )
}

internal const val HEAD_BYTES: Int = 64

internal val HEAD_CODECS: Set<String> = setOf("V_VP9", "A_AC3", "A_EAC3")
