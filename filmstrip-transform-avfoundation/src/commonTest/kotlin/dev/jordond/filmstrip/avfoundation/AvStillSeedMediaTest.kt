package dev.jordond.filmstrip.avfoundation

import dev.jordond.filmstrip.avfoundation.internal.still.FrameAppend
import dev.jordond.filmstrip.avfoundation.internal.still.SEED_SIDE
import dev.jordond.filmstrip.avfoundation.internal.still.STILL_SEED_LENGTH
import dev.jordond.filmstrip.avfoundation.internal.still.STILL_SEED_WRITE_BUDGET
import dev.jordond.filmstrip.avfoundation.internal.still.SeedAttempt
import dev.jordond.filmstrip.avfoundation.internal.still.SeedWrite
import dev.jordond.filmstrip.avfoundation.internal.still.seedFinishFor
import dev.jordond.filmstrip.avfoundation.internal.still.seedLockFor
import dev.jordond.filmstrip.avfoundation.internal.still.seedWriteFor
import dev.jordond.filmstrip.avfoundation.internal.still.stillSeed
import dev.jordond.filmstrip.avfoundation.internal.still.stillSeedAsset
import dev.jordond.filmstrip.avfoundation.internal.still.stillSeedPath
import dev.jordond.filmstrip.avfoundation.internal.still.waitsForSeedInput
import dev.jordond.filmstrip.avfoundation.internal.still.writeSeedMovie
import dev.jordond.filmstrip.avfoundation.internal.time.MEDIA_TIMESCALE
import dev.jordond.filmstrip.avfoundation.internal.time.toDuration
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.test.TestScratch
import io.kotest.assertions.withClue
import io.kotest.matchers.booleans.shouldBeFalse
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.kotest.matchers.types.shouldBeSameInstanceAs
import io.kotest.matchers.types.shouldNotBeSameInstanceAs
import kotlinx.cinterop.ExperimentalForeignApi
import platform.AVFoundation.AVAssetTrack
import platform.AVFoundation.AVAssetWriterStatusCancelled
import platform.AVFoundation.AVAssetWriterStatusCompleted
import platform.AVFoundation.AVAssetWriterStatusFailed
import platform.AVFoundation.AVAssetWriterStatusUnknown
import platform.AVFoundation.AVAssetWriterStatusWriting
import platform.AVFoundation.AVMediaTypeVideo
import platform.AVFoundation.AVURLAsset
import platform.AVFoundation.naturalTimeScale
import platform.AVFoundation.tracksWithMediaType
import platform.Foundation.NSDate
import platform.Foundation.NSFileManager
import platform.Foundation.NSFileModificationDate
import platform.darwin.DISPATCH_QUEUE_PRIORITY_DEFAULT
import platform.darwin.DISPATCH_TIME_NOW
import platform.darwin.dispatch_async
import platform.darwin.dispatch_get_global_queue
import platform.darwin.dispatch_semaphore_create
import platform.darwin.dispatch_semaphore_signal
import platform.darwin.dispatch_semaphore_wait
import platform.darwin.dispatch_time
import platform.posix.usleep
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.fail
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalForeignApi::class)
class AvStillSeedMediaTest {
  private val root = TestScratch.directory

  @BeforeTest
  fun clearSeeds() = SEEDED.forEach { remove(stillSeedPath(FrameRate.of(it), root)) }

  @AfterTest
  fun dropSeeds() = SEEDED.forEach { remove(stillSeedPath(FrameRate.of(it), root)) }

  @Test
  fun `writes one file per frame rate however many times it is asked`() {
    val before = seedFiles()

    RATES.forEach { rate ->
      val opened = withClue("no seed was written at $rate fps") { openedSeed(FrameRate.of(rate)).shouldNotBeNull() }
      withClue("no seed came back on a second ask at $rate fps") { openedSeed(FrameRate.of(rate)).shouldNotBeNull() }
      (opened.videoTrack() as? AVAssetTrack)?.naturalTimeScale shouldBe MEDIA_TIMESCALE
    }

    seedFiles() - before shouldBe RATES.map { stillSeedPath(FrameRate.of(it), root).fileName() }.toSet()
  }

  @Test
  fun `writes a seed under the root it is handed and nowhere else`() {
    val shared = stillSeedPath(FrameRate.of(RATE))
    val before = if (exists(shared)) modified(shared) else null

    withClue("no seed was written at $RATE fps") { openedSeed(FrameRate.of(RATE)).shouldNotBeNull() }

    withClue("no seed under $root") { exists(stillSeedPath(FrameRate.of(RATE), root)).shouldBeTrue() }
    withClue("a seed was written to $shared") { (if (exists(shared)) modified(shared) else null) shouldBe before }
  }

  @Test
  fun `reads back the seed an earlier run left behind`() {
    val path = stillSeedPath(FrameRate.of(RATE), root)
    withClue("no seed was written at $RATE fps") { openedSeed(FrameRate.of(RATE)).shouldNotBeNull() }
    age(path)

    withClue("the seed an earlier run wrote was not read back") { openedSeed(FrameRate.of(RATE)).shouldNotBeNull() }

    modified(path) shouldBe AGED
  }

  @Test
  fun `rewrites a seed no writer ever finished`() {
    val path = stillSeedPath(FrameRate.of(RATE), root)
    NSFileManager.defaultManager.createFileAtPath(path, contents = null, attributes = null)

    val asset = withClue("an unfinished seed was not rewritten") { openedSeed(FrameRate.of(RATE)).shouldNotBeNull() }

    withClue("the rewritten seed carries no video track") { asset.videoTrack().shouldNotBeNull() }
    withClue("the rewritten seed runs for ${asset.duration.toDuration()}, not $STILL_SEED_LENGTH") {
      ((asset.duration.toDuration() - STILL_SEED_LENGTH).absoluteValue <= TOLERANCE).shouldBeTrue()
    }
  }

  @Test
  fun `rewrites a seed carrying another rate's frames`() {
    val other = stillSeedPath(FrameRate.of(OTHER_RATE), root)
    withClue("no seed was written at $RATE fps") { openedSeed(FrameRate.of(RATE)).shouldNotBeNull() }
    NSFileManager.defaultManager.copyItemAtPath(stillSeedPath(FrameRate.of(RATE), root), toPath = other, error = null)
    age(other)

    withClue("a seed cut at another rate was not rewritten") { openedSeed(FrameRate.of(OTHER_RATE)).shouldNotBeNull() }

    withClue("the seed at $OTHER_RATE fps was read back at $RATE fps") { modified(other) shouldNotBe AGED }
  }

  @Test
  fun `rewrites a seed written at another timescale`() {
    val path = stillSeedPath(FrameRate.of(RATE), root)
    writeOffGridClip(path, FrameRate.of(RATE), RATE, STILL_SEED_LENGTH, side = SEED_SIDE, timescale = STALE_TIMESCALE)
    age(path)

    val asset = withClue("no seed was opened at $RATE fps") { openedSeed(FrameRate.of(RATE)).shouldNotBeNull() }

    withClue("the seed written at $STALE_TIMESCALE a second was read back") { modified(path) shouldNotBe AGED }
    (asset.videoTrack() as? AVAssetTrack)?.naturalTimeScale shouldBe MEDIA_TIMESCALE
  }

  @Test
  fun `waits on an input its writer has not drained yet`() {
    waitsForSeedInput(AVAssetWriterStatusWriting, ready = false) shouldBe true
  }

  @Test
  fun `stops waiting once the input has room`() {
    waitsForSeedInput(AVAssetWriterStatusWriting, ready = true) shouldBe false
  }

  @Test
  fun `gives up on a writer that is not writing`() {
    STOPPED.forEach { status ->
      withClue("waited on a writer at status $status") { waitsForSeedInput(status, ready = false).shouldBeFalse() }
      withClue("waited on a writer at status $status whose input had room") {
        waitsForSeedInput(status, ready = true).shouldBeFalse()
      }
    }
  }

  @Test
  fun `counts only a wait that ran out as worth asking again`() {
    seedWriteFor(FrameAppend.Appended) shouldBe SeedWrite.Written
    seedWriteFor(FrameAppend.TimedOut) shouldBe SeedWrite.Slow
    seedWriteFor(FrameAppend.Refused) shouldBe SeedWrite.Failed
    FrameAppend.entries.filter { seedWriteFor(it) == SeedWrite.Slow } shouldBe listOf(FrameAppend.TimedOut)
  }

  @Test
  fun `waits longer than a cold encoder takes to come up`() {
    withClue("a seed write gives up after $STILL_SEED_WRITE_BUDGET, inside the $COLD_START a cold encoder has taken") {
      (STILL_SEED_WRITE_BUDGET > COLD_START).shouldBeTrue()
    }
  }

  @Test
  fun `counts a finish that ran the budget out as worth asking again`() {
    seedFinishFor(abandoned = true, status = AVAssetWriterStatusCancelled) shouldBe SeedWrite.Slow
    seedFinishFor(abandoned = true, status = AVAssetWriterStatusWriting) shouldBe SeedWrite.Slow
  }

  @Test
  fun `leaves a movie closed after the wait gave it up to its writer`() {
    seedFinishFor(abandoned = true, status = AVAssetWriterStatusCompleted) shouldBe SeedWrite.Slow
  }

  @Test
  fun `counts a finish by the state the writer closed in`() {
    seedFinishFor(abandoned = false, status = AVAssetWriterStatusCompleted) shouldBe SeedWrite.Written
    UNFINISHED.forEach { status ->
      seedFinishFor(abandoned = false, status = status) shouldBe SeedWrite.Failed
    }
  }

  @Test
  fun `leaves nothing behind a finish that ran out`() {
    val paths = List(FINISHES) { root + PREFIX + "finish-" + it + ".mov" }
    val writes = paths.associateWith { writeSeedMovie(it, FrameRate.of(RATE), finishBudget = Duration.ZERO) }

    withClue("no finish ran out, so none was left to the writer") {
      writes.values.count { it == SeedWrite.Slow } shouldNotBe 0
    }
    writes.forEach { (path, write) ->
      when (write) {
        SeedWrite.Slow -> withClue("the writer left $path behind") { goneWithin(path).shouldBeTrue() }
        SeedWrite.Written -> withClue("no movie at $path") { exists(path).shouldBeTrue() }
        SeedWrite.Failed -> fail("the writer at $path stopped instead of finishing")
      }
      remove(path)
    }
  }

  @Test
  fun `leaves nothing behind a finish whose file was already removed`() {
    val path = root + PREFIX + "finish-removed.mov"

    val write = writeSeedMovie(path, FrameRate.of(RATE), finishBudget = Duration.ZERO)
    remove(path)

    write shouldNotBe SeedWrite.Failed
    usleep(SETTLE_MICROS)
    withClue("the writer put $path back") { exists(path).shouldBeFalse() }
  }

  @Test
  fun `opens one lock a rate`() {
    withClue("two asks at $RATE fps took locks of their own") {
      seedLockFor(FrameRate.of(RATE)) shouldBeSameInstanceAs seedLockFor(FrameRate.of(RATE))
    }
    withClue("$RATE and $OTHER_RATE fps share a lock") {
      seedLockFor(FrameRate.of(OTHER_RATE)) shouldNotBeSameInstanceAs seedLockFor(FrameRate.of(RATE))
    }
  }

  @Test
  fun `opens a seed at one rate while another rate is held`() {
    withClue("no seed was written at $FREE_RATE fps") { stillSeed(FrameRate.of(FREE_RATE), root).shouldNotBeNull() }
    val held = seedLockFor(FrameRate.of(HELD_RATE))
    held.lock()

    try {
      withClue("a lowering at $FREE_RATE fps waited on the lock held at $HELD_RATE fps") {
        ranOffThread { stillSeed(FrameRate.of(FREE_RATE), root) }.shouldBeTrue()
      }
    } finally {
      held.unlock()
    }
  }

  private fun ranOffThread(block: () -> Unit): Boolean {
    val done = dispatch_semaphore_create(0)
    dispatch_async(dispatch_get_global_queue(DISPATCH_QUEUE_PRIORITY_DEFAULT.toLong(), flags = 0uL)) {
      block()
      dispatch_semaphore_signal(done)
    }
    val budget = dispatch_time(DISPATCH_TIME_NOW, OFF_THREAD_BUDGET.inWholeNanoseconds)
    return dispatch_semaphore_wait(done, budget) == 0L
  }

  private fun openedSeed(frameRate: FrameRate): AVURLAsset? =
    (stillSeedAsset(frameRate, root) as? SeedAttempt.Opened)?.asset

  private fun AVURLAsset.videoTrack() = tracksWithMediaType(AVMediaTypeVideo).firstOrNull()

  private fun seedFiles(): Set<String> =
    NSFileManager.defaultManager
      .contentsOfDirectoryAtPath(root, error = null)
      .orEmpty()
      .filterIsInstance<String>()
      .filter { it.startsWith(PREFIX) }
      .toSet()

  private fun age(path: String) {
    NSFileManager.defaultManager.setAttributes(
      attributes = mapOf<Any?, Any?>(NSFileModificationDate to NSDate(timeIntervalSinceReferenceDate = AGED)),
      ofItemAtPath = path,
      error = null,
    )
  }

  private fun modified(path: String): Double {
    val attributes = NSFileManager.defaultManager.attributesOfItemAtPath(path, error = null)
    val date = attributes?.get(NSFileModificationDate) as? NSDate
    return withClue("nothing at $path to read a date from") { date.shouldNotBeNull() }.timeIntervalSinceReferenceDate
  }

  private fun exists(path: String): Boolean = NSFileManager.defaultManager.fileExistsAtPath(path)

  private fun goneWithin(path: String): Boolean {
    repeat(GONE_POLLS) {
      if (!exists(path)) return true
      usleep(POLL_MICROS)
    }
    return !exists(path)
  }

  private fun remove(path: String) {
    NSFileManager.defaultManager.removeItemAtPath(path, error = null)
  }

  private fun String.fileName(): String = substringAfterLast('/')

  private companion object {
    const val PREFIX = "filmstrip-still-seed-"

    const val FINISHES = 4
    const val POLL_MICROS = 10_000u
    const val GONE_POLLS = 500
    const val SETTLE_MICROS = 500_000u

    const val RATE = 7
    const val OTHER_RATE = 11
    val RATES = setOf(RATE, OTHER_RATE)

    const val HELD_RATE = 13
    const val FREE_RATE = 17

    val SEEDED = RATES + setOf(HELD_RATE, FREE_RATE)

    const val STALE_TIMESCALE = 600

    const val AGED = 1_000_000.0

    val TOLERANCE = STILL_SEED_LENGTH / RATE

    val STOPPED =
      listOf(
        AVAssetWriterStatusUnknown,
        AVAssetWriterStatusFailed,
        AVAssetWriterStatusCancelled,
        AVAssetWriterStatusCompleted,
      )

    val COLD_START = 32.seconds

    val UNFINISHED = STOPPED - AVAssetWriterStatusCompleted + AVAssetWriterStatusWriting

    val OFF_THREAD_BUDGET = 5.seconds
  }
}
