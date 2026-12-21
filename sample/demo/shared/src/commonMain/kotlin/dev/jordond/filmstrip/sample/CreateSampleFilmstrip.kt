package dev.jordond.filmstrip.sample

import dev.jordond.filmstrip.ExperimentalFilmstripApi
import dev.jordond.filmstrip.Filmstrip
import dev.jordond.filmstrip.VideoPipeline

@OptIn(ExperimentalFilmstripApi::class)
fun createSampleFilmstrip(recorder: DiagnosticsRecorder): Filmstrip =
  Filmstrip {
    videoPipeline(VideoPipeline.MultiInput)
    addDiagnosticListener(recorder.asListener())
  }

fun createSampleAppState(): SampleAppState {
  val recorder = DiagnosticsRecorder()
  return SampleAppState(createSampleFilmstrip(recorder), recorder)
}
