package dev.jordond.filmstrip.media3

import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import androidx.media3.inspector.MediaExtractorCompat
import dev.jordond.filmstrip.ComponentRegistry
import dev.jordond.filmstrip.edit.Clip
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.edit.Track
import dev.jordond.filmstrip.edit.outputSlotOf
import dev.jordond.filmstrip.edit.outputSlotTime
import dev.jordond.filmstrip.edit.trackOf
import dev.jordond.filmstrip.effects.BuiltInEffectResolver
import dev.jordond.filmstrip.export.AdjustmentKind
import dev.jordond.filmstrip.export.ExportPath
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.media.MediaOutput
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.media3.Media3ExportProbe.Companion.TIMEOUT
import dev.jordond.filmstrip.media3.internal.route.Media3RoutePicker
import dev.jordond.filmstrip.transform.internal.ResolveResult
import dev.jordond.filmstrip.transform.internal.copy.CopyPacket
import dev.jordond.filmstrip.transform.internal.copy.CopyPrefix
import dev.jordond.filmstrip.transform.internal.copy.copyPrefixOf
import dev.jordond.filmstrip.transform.internal.videoSlots
import io.kotest.assertions.withClue
import io.kotest.matchers.collections.shouldNotBeEmpty
import io.kotest.matchers.comparables.shouldBeLessThan
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.test.runTest
import java.io.File
import java.nio.ByteBuffer
import java.security.MessageDigest
import kotlin.test.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.microseconds
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class Media3CopyGridMediaTest {
  private val probe = Media3ExportProbe()
  private val engine =
    media3ExportEngine(
      ComponentRegistry.Builder().addEffectResolver(BuiltInEffectResolver()).build(),
      routes = Media3RoutePicker.Device,
    )

  @Test
  fun aCopyEndingOnAWholeReorderGroupWritesExactlyTheGrid() =
    runTest(timeout = TIMEOUT) {
      val written = copiedWindow(WHOLE_GROUP_END)

      withClue("the copy wrote $written") {
        written.packets shouldBe written.prefix
        written.packets shouldBe written.slots
        written.slotsCovered shouldBe (0 until written.slots).toList()
      }
    }

  @Test
  fun aCopyEndingInsideAReorderGroupWritesTheSharedPrefix() =
    runTest(timeout = TIMEOUT) {
      val written = copiedWindow(SPLIT_GROUP_END)

      withClue("the window was meant to end inside a reorder group") { (written.prefix > written.slots) shouldBe true }
      withClue("the copy wrote $written") {
        written.packets shouldBe written.prefix
        written.slotsCovered.take(written.slots) shouldBe (0 until written.slots).toList()
      }
    }

  @Test
  fun aCopysAudioEndsWithinOneAccessUnitOfTheTrimEnd() =
    runTest(timeout = TIMEOUT) {
      val unit = accessUnit()
      listOf(WHOLE_GROUP_END, SPLIT_GROUP_END).forEach { end ->
        val written = copiedWindow(end)

        withClue("the copy to $end wrote $written, against a $unit access unit") {
          ((written.audio.shouldNotBeNull() - end).absoluteValue < unit) shouldBe true
        }
      }
    }

  @Test
  fun aCopyWritesTheSourcesOwnSamples() =
    runTest(timeout = TIMEOUT) {
      val written = copiedWindow(SPLIT_GROUP_END)
      val source = probe.fixtureFile(CLIP_LONG)

      listOf(VIDEO, AUDIO).forEach { kind ->
        val copied = written.samples.getValue(kind).shouldNotBeEmpty()
        withClue("the copy's $kind samples against the source's") {
          copied.map { it.digest } shouldBe samplesInDecodeOrder(source, kind).take(copied.size).map { it.digest }
        }
      }
    }

  @Test
  fun aCopysAudioOpensAsFarFromItsVideoAsTheSourcesDoes() =
    runTest(timeout = TIMEOUT) {
      val written = copiedWindow(SPLIT_GROUP_END).samples
      val source = listOf(VIDEO, AUDIO).associateWith { samplesInDecodeOrder(probe.fixtureFile(CLIP_LONG), it) }

      withClue("the copy's first audio sample against its first video sample, then the source's") {
        written.audioLead() shouldBe source.audioLead()
      }
    }

  @Test
  fun aSnappedCopysAudioOpensAsFarFromItsVideoAsTheSourcesDoesAtTheCut() =
    runTest(timeout = TIMEOUT) {
      val unit = accessUnit()
      val written = copiedWindow(TimeRange.of(SNAPPED_START, SNAPPED_END), snapWithin = SNAP_WITHIN)
      val cut = written.start
      val sourceAudio = samplesInDecodeOrder(probe.fixtureFile(CLIP_LONG), AUDIO)
      val sourceLead = cut - sourceAudio.filter { it.time <= cut }.maxOf { it.time }

      withClue("a snapped cut is meant to open past the source's start") { (cut > Duration.ZERO) shouldBe true }
      withClue("the copy cut at $cut opened ${written.samples.audioLead()} ahead, against the source's $sourceLead") {
        ((written.samples.audioLead() - sourceLead).absoluteValue <= unit) shouldBe true
      }
    }

  @Test
  fun aCopyOfAFrameOrTwoEndsItsTracksWhereItsSamplesDo() =
    runTest(timeout = TIMEOUT) {
      val unit = accessUnit()
      val wroteAudio = mutableSetOf<Boolean>()
      SHORT_ENDS.forEach { end ->
        val written = copiedWindow(end)
        val units = (end / unit).toInt()
        wroteAudio += units > 0

        withClue("the copy to $end wrote $written, where $units units of $unit end inside the window") {
          written.packets shouldBe written.prefix
          if (written.prefix == written.slots) written.video shouldBe written.gridEnd
          (written.video >= written.gridEnd) shouldBe true
          if (units == 0) {
            written.audio.shouldBeNull()
            written.adjusted shouldBe listOf(AdjustmentKind.AudioDropped)
          } else {
            (written.audio.shouldNotBeNull() - unit * units).absoluteValue shouldBeLessThan CONTAINER_TICK
            written.adjusted shouldBe emptyList()
          }
          val longest = maxOf(written.video, written.audio ?: Duration.ZERO)
          (written.duration - longest).absoluteValue shouldBeLessThan CONTAINER_TICK
        }
      }
      withClue("the windows were meant to reach a copy with audio to hear and one without") {
        wroteAudio shouldBe setOf(true, false)
      }
    }

  private fun Map<String, List<Sample>>.audioLead(): Duration =
    getValue(VIDEO).minOf { it.time } - getValue(AUDIO).minOf { it.time }

  private suspend fun accessUnit(): Duration =
    AAC_FRAME_SAMPLES.seconds /
      probe
        .infoOf(probe.fixture(CLIP_LONG))
        .audio
        .shouldNotBeNull()
        .sampleRate

  private suspend fun copiedWindow(end: Duration): CopiedWindow = copiedWindow(TimeRange.of(Duration.ZERO, end))

  private suspend fun copiedWindow(
    trim: TimeRange,
    snapWithin: Duration = Duration.ZERO,
  ): CopiedWindow {
    val sourceFile = probe.fixtureFile(CLIP_LONG)
    val source = MediaSource.ofPath(sourceFile.path)
    val composition = Composition(listOf(Track(listOf(Clip(source, trim = trim, snapWithin = snapWithin)))))
    val negotiated =
      when (val result = engine.resolve(composition, ExportSpec())) {
        is ResolveResult.Resolved -> result.composition
        is ResolveResult.Refused -> throw AssertionError("the copy would not lower: ${result.error.message}")
      }
    val plan = probe.plan(composition, ExportSpec())
    withClue("an untouched window is meant to copy") { plan.path shouldBe ExportPath.Copy }

    val finished = probe.finish(plan)
    val file = File(finished.output.shouldBeInstanceOf<MediaOutput.File>().path)
    val rate = negotiated.output.frameRate
    val presented = videoSampleTimes(file)
    return CopiedWindow(
      start =
        negotiated.tracks
          .first()
          .clips
          .single()
          .start,
      slots = negotiated.videoSlots.toInt(),
      prefix = negotiated.copyPrefixOf(packetsInDecodeOrder(sourceFile)).shouldBeInstanceOf<CopyPrefix.Packets>().count,
      packets = presented.size,
      gridEnd = outputSlotTime(negotiated.videoSlots, rate),
      video = videoTrackLength(file),
      audio = if (file.holds(AUDIO)) audioTrackLength(file) else null,
      duration = finished.info.duration,
      adjusted = finished.adjustments.map { it.kind },
      slotsCovered = presented.map { outputSlotOf(it, rate).toInt() },
      samples = listOf(VIDEO, AUDIO).filter { file.holds(it) }.associateWith { samplesInDecodeOrder(file, it) },
    ).also { file.delete() }
  }

  private data class CopiedWindow(
    val start: Duration,
    val slots: Int,
    val prefix: Int,
    val packets: Int,
    val gridEnd: Duration,
    val video: Duration,
    val audio: Duration?,
    val duration: Duration,
    val adjusted: List<AdjustmentKind>,
    val slotsCovered: List<Int>,
    val samples: Map<String, List<Sample>>,
  ) {
    override fun toString(): String =
      "CopiedWindow(start=$start, slots=$slots, prefix=$prefix, packets=$packets, gridEnd=$gridEnd, video=$video, " +
        "audio=$audio, duration=$duration, adjusted=$adjusted, " +
        "slotsCovered=$slotsCovered, " +
        samples.entries.joinToString { (kind, it) -> "$kind${it.size}" } + ")"
  }

  private data class Sample(
    val time: Duration,
    val digest: String,
  )

  private fun packetsInDecodeOrder(file: File): List<CopyPacket> {
    val extractor = MediaExtractorCompat()
    try {
      extractor.setDataSource(Uri.fromFile(file), 0L)
      extractor.selectTrack(extractor.trackOf(VIDEO))
      return buildList {
        while (extractor.sampleTime >= 0) {
          add(
            CopyPacket(
              extractor.sampleTime.microseconds,
              (extractor.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC) != 0,
            ),
          )
          extractor.advance()
        }
      }
    } finally {
      extractor.release()
    }
  }

  private fun samplesInDecodeOrder(
    file: File,
    kind: String,
  ): List<Sample> {
    val extractor = MediaExtractorCompat()
    try {
      extractor.setDataSource(Uri.fromFile(file), 0L)
      extractor.selectTrack(extractor.trackOf(kind))
      val buffer = ByteBuffer.allocate(SAMPLE_BUFFER_BYTES)
      return buildList {
        do {
          val size = extractor.readSampleData(buffer, 0)
          if (size < 0) break
          val bytes = ByteArray(size).also { buffer.get(it, 0, size) }
          add(Sample(extractor.sampleTime.microseconds, bytes.sha256()))
          buffer.clear()
        } while (extractor.advance())
      }
    } finally {
      extractor.release()
    }
  }

  private fun File.holds(kind: String): Boolean {
    val extractor = MediaExtractorCompat()
    try {
      extractor.setDataSource(Uri.fromFile(this), 0L)
      return (0 until extractor.trackCount).any {
        extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith(kind) == true
      }
    } finally {
      extractor.release()
    }
  }

  private fun ByteArray.sha256(): String =
    MessageDigest.getInstance("SHA-256").digest(this).joinToString("") { "%02x".format(it) }

  private fun MediaExtractorCompat.trackOf(kind: String): Int =
    (0 until trackCount).first { getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith(kind) == true }

  private companion object {
    const val CLIP_LONG = "android_export_long.mp4"

    const val VIDEO = "video/"
    const val AUDIO = "audio/"

    const val AAC_FRAME_SAMPLES = 1_024

    const val SAMPLE_BUFFER_BYTES = 4 * 1024 * 1024

    val WHOLE_GROUP_END = 1_010.milliseconds
    val SPLIT_GROUP_END = 1_040.milliseconds

    val SHORT_ENDS = listOf(21.milliseconds, 22.milliseconds, 40.milliseconds, 67.milliseconds)

    val CONTAINER_TICK = 1.milliseconds

    val SNAPPED_START = 4_500.milliseconds
    val SNAPPED_END = 7_250.milliseconds

    val SNAP_WITHIN = 1.seconds
  }
}
