package dev.jordond.filmstrip.sample

import dev.jordond.filmstrip.Filmstrip

fun createSampleFilmstrip(recorder: DiagnosticsRecorder): Filmstrip =
  Filmstrip {
    addDiagnosticListener(recorder.asListener())
  }

fun createSampleAppState(): SampleAppState {
  val recorder = DiagnosticsRecorder()
  return SampleAppState(createSampleFilmstrip(recorder), recorder)
}
