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

/**
 * What the still seed leaves behind in the directory it is kept under, and how long it waits to write one.
 *
 * The seed has to outlive the lowering that wrote it, since the asset it is opened as is read again
 * by every later one, so it cannot be deleted once the write is done. What it can do is live at one
 * path per frame rate, which is what these pin: a run that finds a usable seed reads it instead of
 * writing another, and a run that writes one adds that file and nothing else.
 *
 * The wait is read off the state a poll sees rather than run for real, since an encoder slow enough
 * to be worth waiting on is slower than any test should be. The one case that does take a lock takes
 * it at a rate of its own and opens at another, which is the whole of what a lock a rate buys.
 *
 * Every rate here is one nothing else encodes at, so a case never reads a seed another test left.
 */
@OptIn(ExperimentalForeignApi::class)
class AvStillSeedMediaTest {
  private val root = TestScratch.directory

  @BeforeTest
  fun clearSeeds() = SEEDED.forEach { remove(stillSeedPath(FrameRate.of(it), root)) }

  @AfterTest
  fun dropSeeds() = SEEDED.forEach { remove(stillSeedPath(FrameRate.of(it), root)) }

  // The whole of the leak: a name carrying a fresh UUID left one file per rate per run of the
  // process, none of which anything ever deleted.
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

  // A seed written for a test lands under the root it was handed, so no other process on the machine reads or
  // replaces it.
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

  // A movie is only readable once its writer closes it, so a run killed part way through leaves one
  // that opens carrying nothing. Reading it back would leave the still holding no time at all.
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

  // Everything but the cadence matches, so a seed cut at the wrong rate is the one case the path,
  // the length and the frame size all read as good.
  @Test
  fun `rewrites a seed carrying another rate's frames`() {
    val other = stillSeedPath(FrameRate.of(OTHER_RATE), root)
    withClue("no seed was written at $RATE fps") { openedSeed(FrameRate.of(RATE)).shouldNotBeNull() }
    NSFileManager.defaultManager.copyItemAtPath(stillSeedPath(FrameRate.of(RATE), root), toPath = other, error = null)
    age(other)

    withClue("a seed cut at another rate was not rewritten") { openedSeed(FrameRate.of(OTHER_RATE)).shouldNotBeNull() }

    withClue("the seed at $OTHER_RATE fps was read back at $RATE fps") { modified(other) shouldNotBe AGED }
  }

  // Everything but the timescale matches, so a seed an earlier build wrote at 600 a second reads as good on its path,
  // its length, its frame size and its cadence alike.
  @Test
  fun `rewrites a seed written at another timescale`() {
    val path = stillSeedPath(FrameRate.of(RATE), root)
    writeOffGridClip(path, FrameRate.of(RATE), RATE, STILL_SEED_LENGTH, side = SEED_SIDE, timescale = STALE_TIMESCALE)
    age(path)

    val asset = withClue("no seed was opened at $RATE fps") { openedSeed(FrameRate.of(RATE)).shouldNotBeNull() }

    withClue("the seed written at $STALE_TIMESCALE a second was read back") { modified(path) shouldNotBe AGED }
    (asset.videoTrack() as? AVAssetTrack)?.naturalTimeScale shouldBe MEDIA_TIMESCALE
  }

  // An input says it has room through one flag and nothing else, so what a poll reads is that flag
  // and what the writer behind it is doing.
  @Test
  fun `waits on an input its writer has not drained yet`() {
    waitsForSeedInput(AVAssetWriterStatusWriting, ready = false) shouldBe true
  }

  @Test
  fun `stops waiting once the input has room`() {
    waitsForSeedInput(AVAssetWriterStatusWriting, ready = true) shouldBe false
  }

  // Only a writer that is still writing ever drains its input, so waiting the ceiling out on any of
  // these costs the whole timeout and can never end in a frame.
  @Test
  fun `gives up on a writer that is not writing`() {
    STOPPED.forEach { status ->
      withClue("waited on a writer at status $status") { waitsForSeedInput(status, ready = false).shouldBeFalse() }
      withClue("waited on a writer at status $status whose input had room") {
        waitsForSeedInput(status, ready = true).shouldBeFalse()
      }
    }
  }

  // The split the cache turns on. A frame refused for any reason but the wait is refused the same
  // way on every later lowering, so remembering it costs nothing and asking again costs a write.
  @Test
  fun `counts only a wait that ran out as worth asking again`() {
    seedWriteFor(FrameAppend.Appended) shouldBe SeedWrite.Written
    seedWriteFor(FrameAppend.TimedOut) shouldBe SeedWrite.Slow
    seedWriteFor(FrameAppend.Refused) shouldBe SeedWrite.Failed
    FrameAppend.entries.filter { seedWriteFor(it) == SeedWrite.Slow } shouldBe listOf(FrameAppend.TimedOut)
  }

  // The first VideoToolbox session a process opens can take half a minute to come up on a cold
  // simulator, and every frame of the seed queues behind it. The ceiling has to clear that, or a
  // cold lowering gives up on a write that was only slow.
  @Test
  fun `waits longer than a cold encoder takes to come up`() {
    withClue("a seed write gives up after $STILL_SEED_WRITE_BUDGET, inside the $COLD_START a cold encoder has taken") {
      (STILL_SEED_WRITE_BUDGET > COLD_START).shouldBeTrue()
    }
  }

  // A finish is the same wait as an append, so running the budget out on one leaves the rate worth
  // asking for again rather than remembered as refused.
  @Test
  fun `counts a finish that ran the budget out as worth asking again`() {
    seedFinishFor(abandoned = true, status = AVAssetWriterStatusCancelled) shouldBe SeedWrite.Slow
    seedFinishFor(abandoned = true, status = AVAssetWriterStatusWriting) shouldBe SeedWrite.Slow
  }

  // A finish given up on belongs to its writer, which removes the file whenever it closes. A status
  // read as closed in between is a movie about to go.
  @Test
  fun `leaves a movie closed after the wait gave it up to its writer`() {
    seedFinishFor(abandoned = true, status = AVAssetWriterStatusCompleted) shouldBe SeedWrite.Slow
  }

  // Nothing can be cut from the file until the writer closes it, so a finish that ended anywhere
  // else wrote no seed.
  @Test
  fun `counts a finish by the state the writer closed in`() {
    seedFinishFor(abandoned = false, status = AVAssetWriterStatusCompleted) shouldBe SeedWrite.Written
    UNFINISHED.forEach { status ->
      seedFinishFor(abandoned = false, status = status) shouldBe SeedWrite.Failed
    }
  }

  // A finish that ran out is left to close the file, and the writer clears the file away once it has.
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

  // The lowering removes the staging file as soon as the write answers slow, which is before the
  // writer is done with it.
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

  // What a lock a rate is for. A write runs for as long as the encoder behind it takes, and under
  // one lock over every rate that is every lowering in the process waiting on one cold encoder.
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

  /**
   * Runs [block] on a thread of its own and says whether it finished inside [OFF_THREAD_BUDGET].
   */
  private fun ranOffThread(block: () -> Unit): Boolean {
    val done = dispatch_semaphore_create(0)
    dispatch_async(dispatch_get_global_queue(DISPATCH_QUEUE_PRIORITY_DEFAULT.toLong(), flags = 0uL)) {
      block()
      dispatch_semaphore_signal(done)
    }
    val budget = dispatch_time(DISPATCH_TIME_NOW, OFF_THREAD_BUDGET.inWholeNanoseconds)
    return dispatch_semaphore_wait(done, budget) == 0L
  }

  /**
   * The asset the seed at [frameRate] opened as, or null when the attempt opened nothing.
   */
  private fun openedSeed(frameRate: FrameRate): AVURLAsset? =
    (stillSeedAsset(frameRate, root) as? SeedAttempt.Opened)?.asset

  private fun AVURLAsset.videoTrack() = tracksWithMediaType(AVMediaTypeVideo).firstOrNull()

  /**
   * Every file the seed writer could have left under [root], staging names included.
   */
  private fun seedFiles(): Set<String> =
    NSFileManager.defaultManager
      .contentsOfDirectoryAtPath(root, error = null)
      .orEmpty()
      .filterIsInstance<String>()
      .filter { it.startsWith(PREFIX) }
      .toSet()

  /**
   * Stamps [path] with a date no write could produce, so a rewrite of it is visible.
   */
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

  /**
   * Whether [path] is gone before [GONE_POLLS] looks have passed.
   */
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

    // VideoToolbox's limit. Somewhere past thirty seed movies written in one process it encodes every later movie in
    // software, which ran the HDR exports after this class ten times slower. A zero budget runs out on every finish,
    // so a few are enough.
    const val FINISHES = 4
    const val POLL_MICROS = 10_000u
    const val GONE_POLLS = 500
    const val SETTLE_MICROS = 500_000u

    // Rates no export encodes at, so no case here shares a seed with one that exports for real.
    const val RATE = 7
    const val OTHER_RATE = 11
    val RATES = setOf(RATE, OTHER_RATE)

    // The rate the lock is held at while a seed opens at the other one.
    const val HELD_RATE = 13
    const val FREE_RATE = 17

    // Every rate a case here can leave a seed at.
    val SEEDED = RATES + setOf(HELD_RATE, FREE_RATE)

    // The timescale an earlier build wrote every seed at.
    const val STALE_TIMESCALE = 600

    // Long enough ago that no write could land on it, and after the reference date so no filesystem
    // clamps it.
    const val AGED = 1_000_000.0

    // A container reports the length it was closed at rounded onto its own timescale.
    val TOLERANCE = STILL_SEED_LENGTH / RATE

    // Every state but writing. Only a writer that is writing drains its input, whether it has yet
    // to start or has already stopped.
    val STOPPED =
      listOf(
        AVAssetWriterStatusUnknown,
        AVAssetWriterStatusFailed,
        AVAssetWriterStatusCancelled,
        AVAssetWriterStatusCompleted,
      )

    // The slowest first session seen on a cold simulator in CI.
    val COLD_START = 32.seconds

    // Every state but the one that means the file was closed, a writer still going included.
    val UNFINISHED = STOPPED - AVAssetWriterStatusCompleted + AVAssetWriterStatusWriting

    // Long enough for a thread to start and read a seed already in hand, short enough that a rate
    // waiting on another rate's lock fails rather than hangs.
    val OFF_THREAD_BUDGET = 5.seconds
  }
}
