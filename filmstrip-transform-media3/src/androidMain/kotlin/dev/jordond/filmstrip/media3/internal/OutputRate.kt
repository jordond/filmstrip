package dev.jordond.filmstrip.media3.internal

import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.SonicAudioProcessor
import dev.jordond.filmstrip.export.ExportPath
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedComposition

internal fun ResolvedComposition.outputRateProcessors(): List<AudioProcessor> {
  val planned = output.audioFormat?.sampleRate ?: return emptyList()
  val sources =
    tracks
      .flatMap { it.clips }
      .mapNotNull { clip ->
        clip.audioTrack
          ?.track
          ?.sampleRate
          ?.takeIf { it > 0 }
      }
  if (path == ExportPath.Copy || sources.all { it == planned }) return emptyList()
  return listOf(SonicAudioProcessor().apply { setOutputSampleRateHz(planned) })
}
