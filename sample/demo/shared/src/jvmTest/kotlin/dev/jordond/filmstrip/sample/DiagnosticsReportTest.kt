package dev.jordond.filmstrip.sample

import dev.jordond.filmstrip.Filmstrip
import dev.jordond.filmstrip.FilmstripVersion
import dev.jordond.filmstrip.export.VideoQuality
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.testing.testMediaInfo
import dev.jordond.filmstrip.testing.testVideoTrack
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlin.test.Test

class DiagnosticsReportTest {
  private val recorder = DiagnosticsRecorder()
  private val state =
    SampleAppState(
      filmstrip = Filmstrip { autoRegister(false) },
      recorder = recorder,
      scope = CoroutineScope(Dispatchers.Unconfined),
    )

  @Test
  fun `carries the version and the session log`() {
    recorder.record("export.failed", "error" to "NoEncoder")

    val report = state.diagnosticsReport()

    report.markdown shouldContain FilmstripVersion.name
    report.markdown shouldContain "export.failed"
    report.json shouldContain "export.failed"
  }

  @Test
  fun `keeps each level of a failure's causes apart on its log line`() {
    recorder.record("webcodecs.failure", "causes" to "Error: Encoder closed.\nOperationError: Hardware gone.")

    val report = state.diagnosticsReport()

    report.markdown shouldContain "causes=Error: Encoder closed. | OperationError: Hardware gone."
  }

  @Test
  fun `carries the quality tier and the key frame interval of the export asked for`() {
    state.options.quality = VideoQuality.Medium
    state.options.keyFrameSeconds = 2

    val report = state.diagnosticsReport()

    report.markdown shouldContain "quality Medium"
    report.markdown shouldContain "key frame every 2s"
    report.json shouldContain "keyFrameIntervalMs"
    report.json shouldContain "2000"
  }

  @Test
  fun `says a mirrored still is mirrored after its turn`() {
    val mirrored = testMediaInfo(video = testVideoTrack(rotationDegrees = 90, mirrored = true))
    val plain = testMediaInfo(video = testVideoTrack(rotationDegrees = 90))

    mirrored.summary() shouldContain "rotation 90 then mirrored"
    plain.summary() shouldNotContain "mirrored"
  }

  @Test
  fun `never repeats the path of a picked file`() {
    state.onPicked(MediaSource.ofPath("/Users/someone/Movies/holiday in crete.mp4"), "holiday in crete.mp4")

    val report = state.diagnosticsReport()

    report.markdown shouldNotContain "holiday"
    report.json shouldNotContain "holiday"
    report.json shouldNotContain "/Users/someone"
    report.markdown shouldContain ".mp4"
  }

  @Test
  fun `names the sample clip a session started from`() {
    val preset = samplePresets.first()
    state.onPicked(MediaSource.ofPath("/tmp/${preset.fileName}"), preset.name, preset)

    val report = state.diagnosticsReport()

    report.markdown shouldContain preset.name
    report.markdown shouldContain preset.fileName
  }

  @Test
  fun `keeps the log inside its limit`() {
    val small = DiagnosticsRecorder(limit = 3)
    repeat(10) { index -> small.record("event.$index") }

    small.events shouldHaveSize 3
    small.events.map { it.label } shouldContain "event.9"
    small.events.map { it.label } shouldNotContain "event.0"
  }
}
