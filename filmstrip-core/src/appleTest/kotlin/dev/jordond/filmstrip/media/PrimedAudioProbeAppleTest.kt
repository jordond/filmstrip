package dev.jordond.filmstrip.media

import dev.jordond.filmstrip.internal.PlatformProber
import dev.jordond.filmstrip.internal.probe
import dev.jordond.filmstrip.test.PrimedAudio
import io.kotest.assertions.withClue
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.test.runTest
import kotlinx.io.buffered
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem
import kotlinx.io.files.SystemTemporaryDirectory
import kotlin.random.Random
import kotlin.test.AfterTest
import kotlin.test.Test

class PrimedAudioProbeAppleTest {
  private val path =
    Path(SystemTemporaryDirectory, "filmstrip-primed-aac-${Random.nextLong(0, Long.MAX_VALUE)}.mp4").also { file ->
      SystemFileSystem.sink(file).buffered().use { it.write(PrimedAudio.mp4()) }
    }
  private val fragmented =
    Path(SystemTemporaryDirectory, "filmstrip-fragmented-aac-${Random.nextLong(0, Long.MAX_VALUE)}.mp4").also { file ->
      SystemFileSystem.sink(file).buffered().use { it.write(PrimedAudio.fragmentedMp4()) }
    }

  @AfterTest
  fun removeFile() {
    SystemFileSystem.delete(path, mustExist = false)
    SystemFileSystem.delete(fragmented, mustExist = false)
  }

  @Test
  fun aPathReportsTheLengthTheMovieHeaderPresents() =
    runTest {
      durationOf(MediaSource.ofPath(path.toString())) shouldBe PrimedAudio.presentedLength
    }

  @Test
  fun aFileUriReportsTheLengthTheMovieHeaderPresents() =
    runTest {
      durationOf(MediaSource.ofUri("file://$path")) shouldBe PrimedAudio.presentedLength
    }

  @Test
  fun bytesReportTheLengthTheMovieHeaderPresents() =
    runTest {
      durationOf(MediaSource.ofBytes(PrimedAudio.mp4(), FormatHint.Mp4)) shouldBe PrimedAudio.presentedLength
    }

  @Test
  fun aFragmentedPathReportsTheLengthItsFragmentsPresent() =
    runTest {
      durationOf(MediaSource.ofPath(fragmented.toString())) shouldBe sharedLengthOf(PrimedAudio.fragmentedMp4())
    }

  @Test
  fun fragmentedBytesReportTheLengthTheirFragmentsPresent() =
    runTest {
      val bytes = PrimedAudio.fragmentedMp4(edit = false)

      durationOf(MediaSource.ofBytes(bytes, FormatHint.Mp4)) shouldBe sharedLengthOf(bytes)
    }

  private suspend fun sharedLengthOf(bytes: ByteArray) =
    movieDurationOf(bytes.size.toLong()) { start, count ->
      bytes.copyOfRange(start.toInt(), minOf(bytes.size, start.toInt() + count))
    }

  private suspend fun durationOf(source: MediaSource) =
    withClue("probing $source") {
      PlatformProber()
        .probe(source)
        .shouldBeInstanceOf<ProbeResult.Success>()
        .info.duration
    }
}
