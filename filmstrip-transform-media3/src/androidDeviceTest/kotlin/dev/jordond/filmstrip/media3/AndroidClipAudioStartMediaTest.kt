package dev.jordond.filmstrip.media3

import dev.jordond.filmstrip.edit.CLIP_SPEED_RANGE
import dev.jordond.filmstrip.edit.Clip
import dev.jordond.filmstrip.edit.ClipSpeed
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.edit.audioFramesOf
import dev.jordond.filmstrip.edit.outputLengthOf
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.export.ExportStatus
import dev.jordond.filmstrip.media.AudioTrackId
import dev.jordond.filmstrip.media.MediaOutput
import dev.jordond.filmstrip.media.MediaSink
import dev.jordond.filmstrip.media.MediaSource
import io.kotest.assertions.withClue
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.abs
import kotlin.test.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes

class AndroidClipAudioStartMediaTest {
  private val probe = Media3ExportProbe()

  @Test
  fun aTrimmedClipAtSpeedOnePlacesItsAudioOnTheSharedTime() =
    runTest(timeout = TIMEOUT) {
      assertClickLands(1.0)
    }

  @Test
  fun aTrimmedClipInTheMiddleOfTheSpeedRangePlacesItsAudioOnTheSharedTime() =
    runTest(timeout = TIMEOUT) {
      assertClickLands(0.5)
    }

  @Test
  fun aTrimmedFastClipPlacesItsAudioOnTheSharedTime() =
    runTest(timeout = TIMEOUT) {
      assertClickLands(2.0)
    }

  @Test
  fun aTrimmedClipAtTheSlowEndOfTheRangePlacesItsAudioOnTheSharedTime() =
    runTest(timeout = TIMEOUT) {
      assertClickLands(CLIP_SPEED_RANGE.start)
    }

  @Test
  fun aTrimmedClipAtTheFastEndOfTheRangePlacesItsAudioOnTheSharedTime() =
    runTest(timeout = TIMEOUT) {
      assertClickLands(CLIP_SPEED_RANGE.endInclusive)
    }

  @Test
  fun aTrimmedClipWhoseFileNameReadsAsAUriPlacesItsAudioOnTheSharedTime() =
    runTest(timeout = TIMEOUT) {
      val file = probe.fixtureFile(CLICK).let { it.copyTo(File(it.parentFile, URI_LIKE_NAME), overwrite = true) }
      try {
        assertClickLands(1.0, MediaSource.ofPath(file.path))
      } finally {
        file.delete()
      }
    }

  @Test
  fun aClipFromASourceWithTwoAudioTracksOpensOnTheTrackItNames() =
    runTest(timeout = TIMEOUT) {
      val click = probe.fixtureFile(CLICK)
      val single = File(click.parentFile, "click_one_audio.mp4")
      val twin = File(click.parentFile, "click_two_audio.mp4")
      try {
        remuxed(click, single, listOf(AudioCopy()))
        remuxed(click, twin, listOf(AudioCopy(DECOY_RATE), AudioCopy()))
        val expected = readingsOf(1.0, MediaSource.ofPath(single.path))
        val second = probe.infoOf(MediaSource.ofPath(twin.path)).audioTracks[1].id
        val read = readingsOf(1.0, MediaSource.ofPath(twin.path), second)
        val off =
          read.zip(expected).filter { (twoTracks, oneTrack) ->
            abs(twoTracks.frames - oneTrack.frames) >
              CLICK_TOLERANCE
          }
        withClue(
          "two audio tracks placed the click at ${read.joinToString()}, one track at ${expected.joinToString()}",
        ) {
          off.shouldBeEmpty()
        }
      } finally {
        single.delete()
        twin.delete()
      }
    }

  private suspend fun assertClickLands(
    speed: Double,
    source: MediaSource = probe.fixture(CLICK),
  ) {
    val readings = readingsOf(speed, source)
    val period = readings.first().sampleRate / SONIC_MINIMUM_PITCH_HZ
    val tolerance = if (speed == 1.0) CLICK_TOLERANCE.toDouble() else period * maxOf(1.0, 1 / speed - 1)
    val off = readings.filter { abs(it.frames) > tolerance }
    withClue("at speed $speed the click landed off its shared time by ${readings.joinToString()}") {
      off.shouldBeEmpty()
    }
  }

  private suspend fun readingsOf(
    speed: Double,
    source: MediaSource,
    audioTrack: AudioTrackId? = null,
  ): List<Reading> =
    TRIM_STARTS.map { start ->
      val clip =
        Clip(
          source,
          TimeRange.of(start, start + TRIM_LENGTH),
          speed = ClipSpeed.Constant(speed),
          audioTrack = audioTrack,
        )
      val file = exported(compositionHearing(clip, probe.fixture(CLICK)))
      val audio = decodeAudio(file)
      file.delete()
      val peak = audio.samples.indices.maxBy { abs(audio.samples[it]) }
      val expected = audioFramesOf(outputLengthOf(CLICK_AT - start, speed), audio.sampleRate)
      Reading(start, peak - expected, audio.sampleRate)
    }

  private class Reading(
    val start: Duration,
    val frames: Long,
    val sampleRate: Int,
  ) {
    override fun toString(): String = "$frames frames (${frames * 1_000.0 / sampleRate} ms) trimmed from $start"
  }

  private suspend fun exported(edit: Composition): File {
    val statuses =
      withContext(Dispatchers.Default) { probe.filmstrip.export(edit, ExportSpec(), MediaSink.temporary()).toList() }
    val finished = statuses.last()
    if (finished is ExportStatus.Failure) throw AssertionError("export failed: ${finished.error.message}")
    val written = finished.shouldBeInstanceOf<ExportStatus.Success>().output
    return File(written.shouldBeInstanceOf<MediaOutput.File>().path)
  }

  private companion object {
    val TIMEOUT = 3.minutes
    const val CLICK = "android_click.mp4"
    const val URI_LIKE_NAME = "clip #1.mp4"
    const val DECOY_RATE = 44_100

    val CLICK_AT = 310.milliseconds
    val TRIM_LENGTH = 350.milliseconds

    val TRIM_STARTS =
      listOf(Duration.ZERO, 10.milliseconds, 200.milliseconds, 210.milliseconds, 192.milliseconds)

    const val CLICK_TOLERANCE = 8

    const val SONIC_MINIMUM_PITCH_HZ = 65
  }
}
