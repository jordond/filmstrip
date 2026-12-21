package dev.jordond.filmstrip.avfoundation

import dev.jordond.filmstrip.ComponentRegistry
import dev.jordond.filmstrip.Filmstrip
import dev.jordond.filmstrip.FilmstripError
import dev.jordond.filmstrip.avfoundation.internal.composition.toAvComposition
import dev.jordond.filmstrip.avfoundation.internal.copiedRuns
import dev.jordond.filmstrip.avfoundation.internal.export.AvDriver
import dev.jordond.filmstrip.avfoundation.internal.interop.pastCap
import dev.jordond.filmstrip.avfoundation.internal.interop.syncSampleAtOrBefore
import dev.jordond.filmstrip.avfoundation.internal.time.MEDIA_TICK
import dev.jordond.filmstrip.avfoundation.internal.time.toDuration
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.compositionOf
import dev.jordond.filmstrip.effects.BuiltInEffectResolver
import dev.jordond.filmstrip.effects.color.brightness
import dev.jordond.filmstrip.export.CopyBlocker
import dev.jordond.filmstrip.export.ExportPath
import dev.jordond.filmstrip.export.ExportPlan
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.export.ExportStatus
import dev.jordond.filmstrip.export.Verdict
import dev.jordond.filmstrip.internal.chainedProber
import dev.jordond.filmstrip.internal.period
import dev.jordond.filmstrip.media.MediaSink
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.media.describe
import dev.jordond.filmstrip.test.TestScratch
import dev.jordond.filmstrip.transform.internal.ResolveResult
import dev.jordond.filmstrip.transform.internal.copy.CopyPrefix
import dev.jordond.filmstrip.transform.internal.copy.copyPrefixOf
import dev.jordond.filmstrip.transform.internal.probe.OpeningRead
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedComposition
import dev.jordond.filmstrip.transform.internal.videoSlots
import io.kotest.assertions.withClue
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.readValue
import kotlinx.cinterop.useContents
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import platform.AVFoundation.AVAsset
import platform.AVFoundation.AVAssetTrack
import platform.AVFoundation.AVAssetTrackSegment
import platform.AVFoundation.AVMediaTypeAudio
import platform.AVFoundation.AVMediaTypeVideo
import platform.AVFoundation.AVURLAsset
import platform.AVFoundation.segments
import platform.AVFoundation.tracksWithMediaType
import platform.Foundation.NSFileManager
import platform.Foundation.NSURL
import kotlin.test.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalForeignApi::class)
class AppleFastTrimMediaTest {
  private val filmstrip = Filmstrip { avFoundationBackend() }

  @Test
  fun `plans an untouched snapped trim as a copy`() =
    runTest(timeout = TIMEOUT) {
      val resolved = trimmed()

      resolved.path shouldBe ExportPath.Copy
      resolved.tracks
        .first()
        .clips
        .single()
        .startsAtKeyFrame shouldBe true
    }

  @Test
  fun `opens the cut on the sync sample at or before the trim`() =
    runTest(timeout = TIMEOUT) {
      val long = fixture(LONG)
      val resolved = trimmed()

      val cut =
        withClue("no video cut") {
          resolved
            .toAvComposition()
            .composition
            .firstCut(AVMediaTypeVideo)
            .shouldNotBeNull()
        }
      val opening = sourceTrack(long, AVMediaTypeVideo).syncSampleAtOrBefore(TRIM_START)

      cut.start shouldBe opening
      withClue("the cut opened at ${cut.start} rather than earlier than $TRIM_START") {
        (cut.start < TRIM_START).shouldBeTrue()
      }
      withClue("the cut fell back to the start of the file instead of snapping") {
        (cut.start > Duration.ZERO).shouldBeTrue()
      }
    }

  @Test
  fun `moves the cut no further back than it has to`() =
    runTest(timeout = TIMEOUT) {
      val long = fixture(LONG)
      val track = sourceTrack(long, AVMediaTypeVideo)
      val opening =
        withClue("no sync sample before $TRIM_START") {
          track.syncSampleAtOrBefore(TRIM_START).shouldNotBeNull()
        }

      track.syncSampleAtOrBefore(opening + (TRIM_START - opening) / 2) shouldBe opening
    }

  @Test
  fun `opens on a sample that is itself a sync sample`() =
    runTest(timeout = TIMEOUT) {
      val long = fixture(LONG)
      val track = sourceTrack(long, AVMediaTypeVideo)

      val opening =
        withClue("no sync sample before $TRIM_START") {
          track.syncSampleAtOrBefore(TRIM_START).shouldNotBeNull()
        }

      opening shouldBe track.syncSampleAtOrBefore(opening)
    }

  @Test
  fun `answers the planner what the track itself answers`() =
    runTest(timeout = TIMEOUT) {
      val long = fixture(LONG)
      val track = sourceTrack(long, AVMediaTypeVideo)

      val throughDriver =
        withContext(Dispatchers.Default) {
          driver().syncSampleAtOrBefore(MediaSource.ofPath(long), TRIM_START)
        }.shouldBeInstanceOf<OpeningRead.At>().opening

      throughDriver shouldBe track.syncSampleAtOrBefore(TRIM_START)
    }

  @Test
  fun `refuses the plan when the sync sample read fails`() =
    runTest(timeout = TIMEOUT) {
      val components = ComponentRegistry.Builder().addEffectResolver(BuiltInEffectResolver()).build()
      val prober = chainedProber(components)
      val engine = avFoundationExportEngine(components, prober, AvDriver(prober, components, syncSampleCap = 1))

      val refused =
        withContext(Dispatchers.Default) { engine.resolve(snapping(fixture(LONG)), ExportSpec()) }
          .shouldBeInstanceOf<ResolveResult.Refused>()

      val error = refused.error.shouldBeInstanceOf<FilmstripError.SourceUnreadable>()
      error.source shouldBe MediaSource.ofPath(fixture(LONG)).describe()
      error.message shouldBe pastCap(1)
    }

  @Test
  fun `lays a cut for each run of the copy's video on the grid`() =
    runTest(timeout = TIMEOUT) {
      val resolved = trimmed()

      val cuts =
        resolved
          .toAvComposition()
          .composition
          .joinedCuts(AVMediaTypeVideo)
      val runs = resolved.copiedRuns(writesCopy = false).shouldNotBeNull()
      withClue("the window was meant to write frames past the grid") {
        (resolved.copyPrefix.shouldNotBeNull().count > resolved.videoSlots).shouldBeTrue()
      }

      withClue("the cuts ${cuts.map { it.start to it.end }} against the runs") {
        cuts.size shouldBe runs.size
        cuts.zip(runs).forEach { (cut, run) ->
          ((cut.start - run.start).absoluteValue <= MEDIA_TICK).shouldBeTrue()
          ((cut.end - run.end.shouldNotBeNull()).absoluteValue <= MEDIA_TICK).shouldBeTrue()
        }
      }
    }

  @Test
  fun `cuts the audio from the same place as the picture`() =
    runTest(timeout = TIMEOUT) {
      val composition = trimmed().toAvComposition().composition

      val video = composition.firstCut(AVMediaTypeVideo)
      val audio =
        withClue("the copy wrote no audio track to keep in step with the picture") {
          composition.firstCut(AVMediaTypeAudio).shouldNotBeNull()
        }

      audio.start shouldBe video?.start
    }

  @Test
  fun `cuts exactly where asked when an effect makes it re-encode`() =
    runTest(timeout = TIMEOUT) {
      val long = fixture(LONG)
      val graded =
        compositionOf {
          clip(MediaSource.ofPath(long)) {
            trim(TRIM_START, TRIM_END)
            snapWithin(SNAP_WITHIN)
          }
          effects { brightness(1.2f) }
        }
      val resolved = resolved(graded)

      resolved.path shouldBe ExportPath.Transcode
      val cut = resolved.toAvComposition().composition.firstCut(AVMediaTypeVideo)
      cut?.start shouldBe TRIM_START
      cut?.end shouldBe TRIM_END
    }

  @Test
  fun `leaves the cut where it was asked when nothing lets it move`() =
    runTest(timeout = TIMEOUT) {
      val long = fixture(LONG)
      val asked = compositionOf { clip(MediaSource.ofPath(long)) { trim(TRIM_START, TRIM_END) } }

      val plan = plan(asked)
      plan.path shouldBe ExportPath.Transcode
      withClue("the copy was blocked by ${plan.copyBlockedBy} rather than by the trim") {
        (CopyBlocker.TrimNotOnSyncSample in plan.copyBlockedBy).shouldBeTrue()
      }

      val resolved = resolved(asked)
      resolved.tracks
        .first()
        .clips
        .single()
        .startsAtKeyFrame shouldBe false
      resolved
        .toAvComposition()
        .composition
        .firstCut(AVMediaTypeVideo)
        ?.start shouldBe TRIM_START
    }

  @Test
  fun `writes a file that runs from where the copy opened`() =
    runTest(timeout = TIMEOUT) {
      val long = fixture(LONG)
      val opening =
        withClue("no sync sample before $TRIM_START") {
          sourceTrack(long, AVMediaTypeVideo).syncSampleAtOrBefore(TRIM_START).shouldNotBeNull()
        }
      val output = TestScratch.directory + "filmstrip-apple-fast-trim.mp4"

      val written =
        withContext(Dispatchers.Default) {
          filmstrip
            .export(snapping(long), ExportSpec(), MediaSink.ofPath(output))
            .toList()
            .last()
        }

      val resolved = trimmed()
      val packets = readerPacketsOf(sourceTrack(long, AVMediaTypeVideo))
      val opens = packets.indexOfFirst { it.key && it.pts == opening }
      val kept = packets.drop(opens).take(resolved.copyPrefixOf(packets).shouldBeInstanceOf<CopyPrefix.Packets>().count)
      val runs = kept.maxOf { it.pts } + resolved.output.frameRate.period - opening

      val success = written.shouldBeInstanceOf<ExportStatus.Success>()
      val length = success.info.duration
      withClue("the file runs $length, and the copy opened at $opening so it should run $runs") {
        ((length - runs).absoluteValue <= FRAME).shouldBeTrue()
      }
      NSFileManager.defaultManager.removeItemAtPath(output, error = null)
    }

  @Test
  fun `a copy of a frame or two runs to the end of its last frame`() =
    runTest(timeout = TIMEOUT) {
      val long = fixture(LONG)
      val packets = readerPacketsOf(sourceTrack(long, AVMediaTypeVideo))

      SHORT_ENDS.forEach { end ->
        val composition = compositionOf { clip(MediaSource.ofPath(long)) { trim(Duration.ZERO, end) } }
        withClue("an untouched window from the source's start is meant to copy") {
          plan(composition).path shouldBe ExportPath.Copy
        }
        val resolved = resolved(composition)
        val kept = packets.take(resolved.copyPrefixOf(packets).shouldBeInstanceOf<CopyPrefix.Packets>().count)
        val runs = kept.maxOf { it.pts } + resolved.output.frameRate.period
        val output = TestScratch.directory + "filmstrip-apple-short-copy.mp4"

        val written =
          withContext(Dispatchers.Default) {
            filmstrip.export(composition, ExportSpec(), MediaSink.ofPath(output)).toList().last()
          }

        val length = written.shouldBeInstanceOf<ExportStatus.Success>().info.duration
        withClue("the copy to $end runs $length, and its ${kept.size} frames should run $runs") {
          ((length - runs).absoluteValue <= FRAME).shouldBeTrue()
        }
        NSFileManager.defaultManager.removeItemAtPath(output, error = null)
      }
    }

  private fun snapping(source: String): Composition =
    compositionOf {
      clip(MediaSource.ofPath(source)) {
        trim(TRIM_START, TRIM_END)
        snapWithin(SNAP_WITHIN)
      }
    }

  private suspend fun trimmed(): ResolvedComposition = resolved(snapping(fixture(LONG)))

  private suspend fun resolved(composition: Composition): ResolvedComposition =
    withContext(Dispatchers.Default) {
      when (val result = engine().resolve(composition, ExportSpec())) {
        is ResolveResult.Refused -> error(result.error.message)
        is ResolveResult.Resolved -> result.composition
      }
    }

  private suspend fun plan(composition: Composition): ExportPlan =
    withContext(Dispatchers.Default) {
      when (val verdict = filmstrip.plan(composition, ExportSpec())) {
        is Verdict.Capable -> verdict.plan
        is Verdict.Degraded -> verdict.plan
        is Verdict.Incapable -> error("$verdict")
      }
    }

  private fun engine() =
    ComponentRegistry.Builder().addEffectResolver(BuiltInEffectResolver()).build().let { components ->
      avFoundationExportEngine(components)
    }

  private fun driver() =
    AvDriver(
      chainedProber(ComponentRegistry.Builder().addEffectResolver(BuiltInEffectResolver()).build()),
      ComponentRegistry.Builder().build(),
    )

  private fun sourceTrack(
    path: String,
    mediaType: String?,
  ): AVAssetTrack =
    withClue("$path has no $mediaType track") {
      (
        AVURLAsset(
          uRL = NSURL.fileURLWithPath(path),
          options = null,
        ).tracksWithMediaType(mediaType).firstOrNull() as? AVAssetTrack
      ).shouldNotBeNull()
    }

  private companion object {
    const val LONG = "apple_export_long.mp4"

    val TIMEOUT = 2.seconds * 60

    val TRIM_START = 3_500.milliseconds
    val TRIM_END = 7.seconds

    val SNAP_WITHIN = 2.seconds

    val FRAME = 34.milliseconds

    val SHORT_ENDS = listOf(21.milliseconds, 22.milliseconds, 40.milliseconds, 67.milliseconds)
  }
}

@OptIn(ExperimentalForeignApi::class)
private fun AVAsset.firstCut(mediaType: String?): SourceCut? {
  val track = tracksWithMediaType(mediaType).firstOrNull() as? AVAssetTrack ?: return null
  val segment = track.segments.firstOrNull() as? AVAssetTrackSegment ?: return null

  return segment.timeMapping.useContents {
    SourceCut(source.start.readValue().toDuration(), source.duration.readValue().toDuration())
  }
}

@OptIn(ExperimentalForeignApi::class)
private fun AVAsset.joinedCuts(mediaType: String?): List<SourceCut> {
  val track = tracksWithMediaType(mediaType).firstOrNull() as? AVAssetTrack ?: return emptyList()
  return track.segments
    .filterIsInstance<AVAssetTrackSegment>()
    .filterNot { it.empty }
    .map { segment ->
      segment.timeMapping.useContents {
        SourceCut(source.start.readValue().toDuration(), source.duration.readValue().toDuration())
      }
    }.fold(emptyList()) { joined, cut ->
      val last = joined.lastOrNull()
      if (last != null && (cut.start - last.end).absoluteValue <= MEDIA_TICK) {
        joined.dropLast(1) + SourceCut(last.start, cut.end - last.start)
      } else {
        joined + cut
      }
    }
}

private class SourceCut(
  val start: Duration,
  duration: Duration,
) {
  val end: Duration = start + duration
}
