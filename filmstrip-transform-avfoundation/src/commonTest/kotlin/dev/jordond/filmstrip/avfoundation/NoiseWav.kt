package dev.jordond.filmstrip.avfoundation

import dev.jordond.filmstrip.edit.AudioLevel
import dev.jordond.filmstrip.edit.AudioSpec
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.TrackContent
import dev.jordond.filmstrip.edit.compositionOf
import dev.jordond.filmstrip.media.MediaSource
import kotlin.random.Random
import kotlin.time.Duration.Companion.seconds

internal class NoiseWav(
  val sampleRate: Int,
  val channelCount: Int,
  val frames: Int,
  seed: Int,
) {
  val samples: ShortArray =
    Random(seed).let { random ->
      ShortArray(frames * channelCount) { (random.nextInt(-AMPLITUDE, AMPLITUDE)).toShort() }
    }

  fun bytes(): ByteArray {
    val dataBytes = samples.size * BYTES_PER_SAMPLE
    val out = ByteArray(HEADER_BYTES + dataBytes)
    var at = 0

    fun text(value: String) {
      value.forEach { out[at++] = it.code.toByte() }
    }

    fun int(value: Int) {
      repeat(Int.SIZE_BYTES) { out[at++] = (value shr (8 * it)).toByte() }
    }

    fun short(value: Int) {
      repeat(Short.SIZE_BYTES) { out[at++] = (value shr (8 * it)).toByte() }
    }

    text("RIFF")
    int(HEADER_BYTES - 8 + dataBytes)
    text("WAVE")
    text("fmt ")
    int(16)
    short(1)
    short(channelCount)
    int(sampleRate)
    int(sampleRate * channelCount * BYTES_PER_SAMPLE)
    short(channelCount * BYTES_PER_SAMPLE)
    short(BYTES_PER_SAMPLE * 8)
    text("data")
    int(dataBytes)
    samples.forEach { short(it.toInt()) }
    return out
  }

  private companion object {
    const val HEADER_BYTES = 44
    const val BYTES_PER_SAMPLE = 2
    const val AMPLITUDE = 8_000
  }
}

internal fun audioOnlyOf(noise: NoiseWav): Composition =
  compositionOf {
    clip(MediaSource.ofPath(fixture("apple_export_long.mp4"))) {
      trim(0.seconds, (noise.frames / noise.sampleRate).seconds)
      audio(AudioLevel.Mute)
    }
    track(TrackContent.Audio) { clip(MediaSource.ofOwnedBytes(noise.bytes())) }
    audio(AudioSpec.AudioOnly)
  }
