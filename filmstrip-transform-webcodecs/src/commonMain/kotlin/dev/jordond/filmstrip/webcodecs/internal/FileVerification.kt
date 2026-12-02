@file:OptIn(ExperimentalWasmJsInterop::class)

package dev.jordond.filmstrip.webcodecs.internal

import dev.jordond.filmstrip.internal.awaitCatching
import dev.jordond.filmstrip.webcodecs.internal.interop.asDouble
import dev.jordond.filmstrip.webcodecs.internal.interop.asString
import dev.jordond.filmstrip.webcodecs.internal.interop.await
import kotlin.js.ExperimentalWasmJsInterop

internal class VerifiedFile(
  val video: VerifiedVideo?,
  val audio: VerifiedAudio?,
  val decodedFrames: Long,
  val durationUs: Double,
)

internal class VerifiedVideo(
  val codec: String,
)

internal class VerifiedAudio(
  val codec: String,
  val sampleRate: Int,
  val channelCount: Int,
)

internal suspend fun EncodedFile.verify(): VerifiedFile? = verified { readBack() }

internal suspend fun EncodedFile.verifyAudio(): VerifiedFile? = verified { readBackAudio() }

private suspend fun verified(read: suspend () -> VerifiedFile?): VerifiedFile? = awaitCatching { read() }.getOrNull()

private suspend fun EncodedFile.readBack(): VerifiedFile? {
  val reader = reader()
  try {
    val codec =
      reader
        .videoTrack()
        ?.getCodec()
        ?.await()
        ?.asString() ?: return null
    val audio = reader.verifiedAudio()
    val stream = reader.frames(0.0, Double.POSITIVE_INFINITY) ?: return null
    var decoded = 0L
    var durationUs = 0.0
    try {
      while (true) {
        val sample = stream.next() ?: break
        try {
          decoded++
          durationUs = maxOf(durationUs, sample.microsecondTimestamp + sample.microsecondDuration)
        } finally {
          sample.close()
        }
      }
    } finally {
      stream.close()
    }
    return VerifiedFile(VerifiedVideo(codec), audio, decoded, durationUs)
  } finally {
    reader.close()
  }
}

private suspend fun EncodedFile.readBackAudio(): VerifiedFile? {
  val reader = reader()
  try {
    val audio = reader.verifiedAudio() ?: return null
    val stream = reader.samples(0.0, Double.POSITIVE_INFINITY) ?: return null
    var decoded = 0L
    var durationUs = 0.0
    try {
      while (true) {
        val sample = stream.next() ?: break
        try {
          decoded++
          durationUs = maxOf(durationUs, sample.microsecondTimestamp + sample.microsecondDuration)
        } finally {
          sample.close()
        }
      }
    } finally {
      stream.close()
    }
    return VerifiedFile(null, audio, decoded, durationUs)
  } finally {
    reader.close()
  }
}

private suspend fun SourceReader.verifiedAudio(): VerifiedAudio? {
  val track = firstAudioTrack() ?: return null
  val codec = track.getCodec().await()?.asString() ?: return null
  val sampleRate = track.getSampleRate().await().asDouble()
  val channels = track.getNumberOfChannels().await().asDouble()
  return VerifiedAudio(codec, sampleRate.toInt(), channels.toInt())
}
