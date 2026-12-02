package dev.jordond.filmstrip.transform.internal.probe

import dev.jordond.filmstrip.codec.Bitrate
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.ColorSpace
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media.ImageSource
import dev.jordond.filmstrip.media.MediaInfo
import dev.jordond.filmstrip.media.MediaProber
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.media.ProbeResult
import dev.jordond.filmstrip.media.VideoTrackInfo
import dev.jordond.filmstrip.media.trackCodecOf
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.time.Duration.Companion.seconds

// A probe suspends, so this is a cache only if a caller arriving mid-probe waits for the answer
// rather than asking the prober the same question again.
@OptIn(ExperimentalCoroutinesApi::class)
class ProbeCacheTest {
  @Test
  fun `a read arriving while a probe is in flight spawns no probe of its own`() =
    runTest {
      val prober = GatedProber()
      val cache = ProbeCache(prober)

      val first = async { cache.probe(SOURCE) }
      val second = async { cache.probe(SOURCE) }
      runCurrent()

      prober.answer()
      val results = listOf(first.await(), second.await())

      prober.probes shouldBe 1
      results.forEach { it.shouldBeInstanceOf<ProbeResult.Success>().info shouldBe INFO }
    }

  @Test
  fun `a source probed again is answered from the cache`() =
    runTest {
      val prober = GatedProber().apply { answer() }
      val cache = ProbeCache(prober)

      cache.probe(SOURCE)
      val again = cache.probe(SOURCE)

      prober.probes shouldBe 1
      again.shouldBeInstanceOf<ProbeResult.Success>().info shouldBe INFO
    }

  @Test
  fun `a read of one source does not wait on a probe of another`() =
    runTest {
      val prober = GatedProber()
      val cache = ProbeCache(prober)

      val parked = async { cache.probe(SOURCE) }
      runCurrent()

      prober.answer(OTHER)
      val other = cache.probe(OTHER)

      other.shouldBeInstanceOf<ProbeResult.Success>().info shouldBe INFO
      parked.isActive shouldBe true

      prober.answer(SOURCE)
      parked.await().shouldBeInstanceOf<ProbeResult.Success>().info shouldBe INFO
    }

  // The cache keys on the source, and an image source is a value like any other, so two lengths of
  // one photo stay two entries and the same length stays one.
  @Test
  fun `two lengths of the same still are two entries in the cache`() =
    runTest {
      val prober = GatedProber().apply { answer(SHORT_STILL) }.apply { answer(LONG_STILL) }
      val cache = ProbeCache(prober)

      listOf(SHORT_STILL, LONG_STILL, SHORT_STILL).forEach { cache.probe(it) }

      prober.probes shouldBe 2
    }
}

/**
 * A prober that parks until it is told to answer, so one probe can be left in flight while a second
 * caller reaches the cache.
 */
private class GatedProber : MediaProber {
  private val gates = mutableMapOf<MediaSource, CompletableDeferred<Unit>>()

  var probes: Int = 0
    private set

  override suspend fun probe(source: MediaSource): ProbeResult {
    probes++
    gateFor(source).await()
    return ProbeResult.Success(INFO)
  }

  fun answer(source: MediaSource = SOURCE) {
    gateFor(source).complete(Unit)
  }

  private fun gateFor(source: MediaSource): CompletableDeferred<Unit> = gates.getOrPut(source) { CompletableDeferred() }
}

private val SOURCE = MediaSource.of("/fixtures/gated.mp4")

private val OTHER = MediaSource.of("/fixtures/other.mp4")

private val SHORT_STILL = MediaSource.Image(ImageSource.of("/fixtures/still.jpg"), 2.seconds)

private val LONG_STILL = MediaSource.Image(ImageSource.of("/fixtures/still.jpg"), 5.seconds)

private val INFO =
  MediaInfo(
    duration = 6.seconds,
    video =
      VideoTrackInfo(
        codedSize = Size(1920, 1080),
        displaySize = Size(1920, 1080),
        rotationDegrees = 0,
        pixelAspectRatio = 1f,
        frameRate = FrameRate.of(30),
        codec = trackCodecOf("avc1"),
        bitDepth = 8,
        colorSpace = ColorSpace.Bt709,
        hdrTransfer = null,
        bitrate = Bitrate.mbps(12),
        hasAlpha = false,
      ),
    audioTracks = emptyList(),
    isExportable = true,
  )
