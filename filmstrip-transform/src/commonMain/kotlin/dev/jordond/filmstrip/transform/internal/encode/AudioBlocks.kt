package dev.jordond.filmstrip.transform.internal.encode

import dev.jordond.filmstrip.InternalFilmstripApi
import dev.jordond.filmstrip.codec.AudioCodec

/**
 * The one sample rate every backend encodes Opus at.
 *
 * A source at another rate is resampled to it before encoding.
 */
@InternalFilmstripApi
public val OPUS_SAMPLE_RATE: Int = 48_000

/**
 * How many frames one packet of [codec] holds at [sampleRate], or null when the codec has no fixed packet size there.
 *
 * AAC packs 1024 frames at any rate. Opus packs 20 milliseconds, and only the rates Opus defines (8, 12, 16, 24 and
 * 48 kHz) have a whole number of frames in that time, so any other rate gives null.
 */
@InternalFilmstripApi
public fun audioBlockFrames(
  codec: AudioCodec,
  sampleRate: Int,
): Long? =
  when (codec) {
    AudioCodec.Aac -> AAC_BLOCK_FRAMES
    AudioCodec.Opus -> if (sampleRate in OPUS_RATES) sampleRate / OPUS_BLOCKS_PER_SECOND.toLong() else null
    else -> null
  }

private const val AAC_BLOCK_FRAMES = 1_024L

private const val OPUS_BLOCKS_PER_SECOND = 50

private val OPUS_RATES = setOf(8_000, 12_000, 16_000, 24_000, 48_000)
