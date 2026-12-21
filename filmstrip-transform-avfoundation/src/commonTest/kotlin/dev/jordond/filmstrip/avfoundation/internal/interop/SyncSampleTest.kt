package dev.jordond.filmstrip.avfoundation.internal.interop

import dev.jordond.filmstrip.avfoundation.fixture
import dev.jordond.filmstrip.avfoundation.internal.failure.AvLoweringFailure
import dev.jordond.filmstrip.avfoundation.internal.time.toDuration
import io.kotest.assertions.withClue
import io.kotest.matchers.booleans.shouldBeFalse
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.collections.shouldNotBeSorted
import io.kotest.matchers.ints.shouldBeGreaterThan
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.autoreleasepool
import kotlinx.cinterop.reinterpret
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.test.runTest
import platform.AVFoundation.AVAssetReader
import platform.AVFoundation.AVAssetReaderSampleReferenceOutput
import platform.AVFoundation.AVAssetTrack
import platform.AVFoundation.AVMediaTypeVideo
import platform.AVFoundation.AVURLAsset
import platform.AVFoundation.tracksWithMediaType
import platform.CoreFoundation.CFArrayGetCount
import platform.CoreFoundation.CFArrayGetValueAtIndex
import platform.CoreFoundation.CFBooleanGetValue
import platform.CoreFoundation.CFBooleanRef
import platform.CoreFoundation.CFDictionaryGetValue
import platform.CoreFoundation.CFDictionaryRef
import platform.CoreFoundation.CFRelease
import platform.CoreMedia.CMSampleBufferGetNumSamples
import platform.CoreMedia.CMSampleBufferGetPresentationTimeStamp
import platform.CoreMedia.CMSampleBufferGetSampleAttachmentsArray
import platform.CoreMedia.CMSampleBufferRef
import platform.CoreMedia.kCMSampleAttachmentKey_NotSync
import platform.Foundation.NSURL
import kotlin.test.Test
import kotlin.test.assertFailsWith
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.nanoseconds
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalForeignApi::class)
class SyncSampleTest {
  @Test
  fun `finds the same sync sample as a reader on a track with reordered frames`() =
    runTest {
      val track = videoTrackOf(fixture(REORDERED_FIXTURE))
      val reference = readerSamplesOf(track)

      withClue("the fixture's samples arrive in presentation order, so none are reordered") {
        reference.map { it.at }.shouldNotBeSorted()
      }
      track.shouldAgreeWith(reference)
    }

  @Test
  fun `finds the same sync sample as a reader on a track with many sync samples`() =
    runTest {
      val track = videoTrackOf(fixture(LONG_FIXTURE))
      val reference = readerSamplesOf(track)

      withClue("the fixture holds one sync sample, so no cut has an earlier one to skip") {
        reference.count { it.sync } shouldBeGreaterThan 1
      }
      track.shouldAgreeWith(reference)
    }

  @Test
  fun `refuses a walk past more samples than its cap`() =
    runTest {
      val track = videoTrackOf(fixture(LONG_FIXTURE))
      val reference = readerSamplesOf(track)
      val syncs = reference.filter { it.sync }.map { it.at }.sorted()
      val probe = syncs[1] - 1.nanoseconds
      withClue("the walk from the probe back to the first sync sample holds no more frames than the cap") {
        reference.count { it.at > syncs[0] && it.at <= probe } shouldBeGreaterThan SMALL_CAP
      }

      val refused = assertFailsWith<AvLoweringFailure> { track.syncSampleAtOrBefore(probe, cap = SMALL_CAP) }

      refused.error.message shouldContain "$SMALL_CAP frames"
    }

  @Test
  fun `stops the walk when the caller is cancelled`() =
    runTest {
      val track = videoTrackOf(fixture(LONG_FIXTURE))
      var walked = false

      runCatching {
        coroutineScope {
          cancel()
          track.syncSampleAtOrBefore(1.seconds)
          walked = true
        }
      }

      walked.shouldBeFalse()
    }

  @Test
  fun `finds the sync samples either side of a time inside the reach asked for`() =
    runTest {
      listOf(REORDERED_FIXTURE, LONG_FIXTURE).forEach { name ->
        val track = videoTrackOf(fixture(name))
        val reference = readerSamplesOf(track)
        val syncs = reference.filter { it.sync }.map { it.at }.sorted()
        val shown = reference.map { it.at }.distinct().sorted()
        val probes = shown + shown.zipWithNext { a, b -> a + (b - a) / 2 }

        probes.forEach { probe ->
          val from = (probe - REACH).coerceAtLeast(Duration.ZERO)
          val to = probe + REACH
          withClue("$name at $probe within $REACH") {
            track.syncSampleAtOrBefore(probe, floor = from) shouldBe syncs.lastOrNull { it <= probe && it >= from }
            track.syncSampleAfter(probe, ceiling = to) shouldBe syncs.firstOrNull { it > probe && it <= to }
          }
        }
      }
    }

  private suspend fun AVAssetTrack.shouldAgreeWith(reference: List<ReaderSample>) {
    val shown = reference.map { it.at }.distinct().sorted()
    val probes = shown + shown.zipWithNext { a, b -> a + (b - a) / 2 } + (shown.last() + 1.nanoseconds)
    probes.forEach { probe ->
      val expected = reference.filter { it.sync && it.at <= probe }.maxOfOrNull { it.at }
      withClue("the sync sample at or before $probe") { syncSampleAtOrBefore(probe) shouldBe expected }
    }
  }

  private fun videoTrackOf(path: String): AVAssetTrack =
    AVURLAsset(uRL = NSURL.fileURLWithPath(path), options = null)
      .tracksWithMediaType(AVMediaTypeVideo)
      .first() as AVAssetTrack

  private data class ReaderSample(
    val at: Duration,
    val sync: Boolean,
  )

  @OptIn(BetaInteropApi::class)
  private fun readerSamplesOf(track: AVAssetTrack): List<ReaderSample> {
    val reader = AVAssetReader.assetReaderWithAsset(track.asset.shouldNotBeNull(), error = null).shouldNotBeNull()
    val output = AVAssetReaderSampleReferenceOutput(track = track)
    reader.addOutput(output)
    reader.startReading().shouldBeTrue()
    val shift = track.editShift()
    val read = mutableListOf<ReaderSample>()
    while (true) {
      val more =
        autoreleasepool {
          val buffer = output.copyNextSampleBuffer() ?: return@autoreleasepool false
          if (CMSampleBufferGetNumSamples(buffer) > 0) {
            val at = (CMSampleBufferGetPresentationTimeStamp(buffer).toDuration() + shift).coerceAtLeast(Duration.ZERO)
            read += ReaderSample(at, buffer.isSyncSample())
          }
          CFRelease(buffer)
          true
        }
      if (!more) break
    }
    reader.cancelReading()
    return read
  }

  private fun CMSampleBufferRef.isSyncSample(): Boolean {
    val attachments = CMSampleBufferGetSampleAttachmentsArray(this, createIfNecessary = false) ?: return true
    if (CFArrayGetCount(attachments) == 0L) return true
    val sample: CFDictionaryRef = CFArrayGetValueAtIndex(attachments, 0)?.reinterpret() ?: return true
    val notSync: CFBooleanRef =
      CFDictionaryGetValue(sample, kCMSampleAttachmentKey_NotSync)?.reinterpret() ?: return true
    return !CFBooleanGetValue(notSync)
  }

  private companion object {
    const val REORDERED_FIXTURE = "apple_export_a.mp4"
    const val LONG_FIXTURE = "apple_export_long.mp4"
    const val SMALL_CAP = 5
    val REACH: Duration = 250.milliseconds
  }
}
