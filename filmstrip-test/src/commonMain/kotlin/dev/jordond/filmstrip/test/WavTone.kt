package dev.jordond.filmstrip.test

import kotlin.math.PI
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.DurationUnit

/**
 * Builds a mono 16-bit PCM WAV file holding one steady tone, for a test that lays a WAV buffer on an audio track.
 *
 * Every default differs from a fixture video's audio, so a test can tell the tone from the video's sound and check that
 * the output keeps the video's sample rate.
 */
public object WavTone {
  public const val SAMPLE_RATE: Int = 44_100
  public const val FREQUENCY_HZ: Int = 1_200
  public const val AMPLITUDE: Float = 0.5f
  public val LENGTH: Duration = 350.milliseconds

  /**
   * Returns the bytes of a WAV file holding a sine of [frequencyHz] at a peak of [amplitude], [length] long, sampled at
   * [sampleRate].
   */
  public fun bytes(
    frequencyHz: Int = FREQUENCY_HZ,
    length: Duration = LENGTH,
    amplitude: Float = AMPLITUDE,
    sampleRate: Int = SAMPLE_RATE,
  ): ByteArray {
    val frames = (length.toDouble(DurationUnit.SECONDS) * sampleRate).roundToInt()
    val data = frames * BYTES_PER_SAMPLE
    val header =
      ascii("RIFF") + le(HEADER_REST + data, 4) + ascii("WAVEfmt ") + le(FMT_BYTES, 4) + le(PCM, 2) + le(1, 2) +
        le(sampleRate, 4) + le(sampleRate * BYTES_PER_SAMPLE, 4) + le(BYTES_PER_SAMPLE, 2) + le(BITS, 2) +
        ascii("data") + le(data, 4)
    val pcm = ByteArray(data)
    for (frame in 0 until frames) {
      val value = (amplitude * sin(2.0 * PI * frequencyHz * frame / sampleRate) * Short.MAX_VALUE).roundToInt()
      pcm[frame * 2] = value.toByte()
      pcm[frame * 2 + 1] = (value shr 8).toByte()
    }
    return header + pcm
  }

  private fun ascii(text: String): ByteArray = text.encodeToByteArray()

  private fun le(
    value: Int,
    bytes: Int,
  ): ByteArray = ByteArray(bytes) { (value ushr (it * 8)).toByte() }

  private const val PCM = 1
  private const val BITS = 16
  private const val BYTES_PER_SAMPLE = 2
  private const val FMT_BYTES = 16
  private const val HEADER_REST = 36
}
