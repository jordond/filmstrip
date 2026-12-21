package dev.jordond.filmstrip.ffmpeg.support

import dev.jordond.filmstrip.codec.AudioCodec
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.audioFramesOf
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.ffmpeg.support.ExportConstants.AUDIO_SAMPLE_RATE
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedClip
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedTrack
import io.kotest.assertions.withClue
import io.kotest.matchers.shouldBe
import java.io.File
import kotlin.math.ln
import kotlin.math.sqrt
import kotlin.time.Duration
import kotlin.time.DurationUnit

internal class NoiseSource(
  val file: File,
  val level: Float,
) {
  val source: MediaSource = MediaSource.ofPath(file.absolutePath)
}

internal fun noiseSource(
  seed: Int,
  amplitude: Double,
  length: Duration,
  withPicture: Boolean = true,
): NoiseSource {
  val seconds = length.toDouble(DurationUnit.SECONDS)
  val target = File.createTempFile("filmstrip-noise", if (withPicture) ".mp4" else ".m4a").also { it.deleteOnExit() }
  val command = mutableListOf(hostFfmpeg, "-y", "-hide_banner", "-loglevel", "error")
  command += listOf("-f", "lavfi", "-i", "anoisesrc=d=$seconds:c=white:r=$AUDIO_SAMPLE_RATE:a=$amplitude:seed=$seed")
  if (withPicture) {
    command += listOf("-f", "lavfi", "-i", "color=c=gray:s=160x120:r=10:d=$seconds,format=yuv420p")
    command += listOf("-c:v", "libx264", "-pix_fmt", "yuv420p")
  }
  command += listOf("-c:a", "aac", "-b:a", "256k", "-shortest", target.absolutePath)
  val process = ProcessBuilder(command).redirectErrorStream(true).start()
  val log = process.inputStream.readAllBytes().decodeToString()
  withClue("ffmpeg could not write the noise source: $log") { process.waitFor() shouldBe 0 }
  val samples = decodedAudio(target.absolutePath)
  val trimmed = samples.size / NOISE_TRIM_DIVISOR
  return NoiseSource(target, samples.rms(trimmed, samples.size - trimmed))
}

internal val LOSSLESS_AUDIO = ExportSpec(heightPx = 120, audioCodec = AudioCodec.Alac)

internal fun FloatArray.rms(
  from: Int,
  to: Int,
): Float {
  var sum = 0.0
  for (index in from until to) sum += this[index].toDouble() * this[index]
  return sqrt(sum / (to - from)).toFloat()
}

internal fun FloatArray.stepAt(
  from: Int,
  to: Int,
): Int {
  val prefix = DoubleArray(to - from + 1)
  for (index in from until to) prefix[index - from + 1] = prefix[index - from] + this[index].toDouble() * this[index]
  val total = to - from
  var best = from
  var bestCost = Double.MAX_VALUE
  for (split in STEP_MARGIN until total - STEP_MARGIN) {
    val left = prefix[split] / split
    val right = (prefix[total] - prefix[split]) / (total - split)
    val cost = split * ln(left) + (total - split) * ln(right)
    if (cost < bestCost) {
      bestCost = cost
      best = from + split
    }
  }
  return best
}

internal fun samplesOf(length: Duration): Long = audioFramesOf(length, AUDIO_SAMPLE_RATE)

internal class CrossfadeRead(
  val track: ResolvedTrack,
  val samples: FloatArray,
  private val sources: Map<MediaSource, NoiseSource>,
) {
  fun levelOf(clip: ResolvedClip): Float = checkNotNull(sources[clip.source]).level

  fun gainOf(
    clip: ResolvedClip,
    at: Duration,
  ): Float = clip.gain.gainAt(at - clip.span.start)

  fun powerSum(
    outgoing: ResolvedClip,
    incoming: ResolvedClip,
    at: Duration,
  ): Float {
    val from = gainOf(outgoing, at) * levelOf(outgoing)
    val into = gainOf(incoming, at) * levelOf(incoming)
    return sqrt(from * from + into * into)
  }
}

internal suspend fun FfmpegExportFixture.crossfadeRead(
  composition: Composition,
  noise: List<NoiseSource>,
  extra: List<MediaSource> = emptyList(),
  trackIndex: Int = 0,
): CrossfadeRead {
  val output = File.createTempFile("filmstrip-crossfade", ".mp4").also { it.delete() }
  exported(plannedRun(composition, LOSSLESS_AUDIO), output)
  val track = plannedTracks(composition, LOSSLESS_AUDIO, noise.map { it.source } + extra)[trackIndex]
  val samples = decodedAudio(output.absolutePath)
  output.delete()
  return CrossfadeRead(track, samples, noise.associate { it.source to it })
}

private const val NOISE_TRIM_DIVISOR = 10
private const val STEP_MARGIN = 200
