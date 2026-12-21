package dev.jordond.filmstrip.avfoundation.internal.writer

import dev.jordond.filmstrip.FilmstripError
import dev.jordond.filmstrip.edit.outputSlotTime
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media.MediaOutput
import dev.jordond.filmstrip.test.TestScratch
import io.kotest.assertions.withClue
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import platform.AVFoundation.AVAssetReaderStatusCancelled
import platform.AVFoundation.AVAssetReaderStatusReading
import platform.AVFoundation.AVAssetWriterStatus
import platform.AVFoundation.AVAssetWriterStatusCancelled
import platform.AVFoundation.AVAssetWriterStatusCompleted
import platform.AVFoundation.AVAssetWriterStatusFailed
import platform.AVFoundation.AVAssetWriterStatusWriting
import platform.CoreMedia.CMSampleBufferRef
import platform.Foundation.NSFileManager
import platform.Foundation.NSURL
import platform.Foundation.NSUUID
import platform.darwin.DISPATCH_TIME_NOW
import platform.darwin.dispatch_async
import platform.darwin.dispatch_semaphore_create
import platform.darwin.dispatch_semaphore_signal
import platform.darwin.dispatch_semaphore_wait
import platform.darwin.dispatch_sync
import platform.darwin.dispatch_time
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.microseconds
import kotlin.time.Duration.Companion.milliseconds

@OptIn(ExperimentalForeignApi::class)
class WriterSessionMediaTest {
  private val written = "${TestScratch.directory}writer-session-${NSUUID().UUIDString}.mov"

  @AfterTest
  fun removeOutput() {
    NSFileManager.defaultManager.removeItemAtPath(written, error = null)
  }

  @Test
  fun `a run that drains finishes the file and reports how far it wrote`() =
    runTest {
      val rig = WriterSessionRig(written)

      rig.session(clockFrameRate = null).drive()

      rig.outcome.await() shouldBe WriterOutcome.Completed
      withClue("no file was written at $written") {
        NSFileManager.defaultManager.fileExistsAtPath(written).shouldBeTrue()
      }
      withClue("wrote to ${rig.writtenMicros} us") {
        (rig.writtenMicros.microseconds > 1_900_000.microseconds).shouldBeTrue()
      }
    }

  @Test
  fun `a run that stops at the held tail still finishes the file`() =
    runTest {
      val rig = WriterSessionRig(written)

      rig.session(clockFrameRate = RATE, videoSlots = SLOTS).drive()

      rig.outcome.await() shouldBe WriterOutcome.Completed
      withClue("wrote to ${rig.writtenMicros} us, past slot $SLOTS") {
        (rig.writtenMicros.microseconds < outputSlotTime(SLOTS, FrameRate.of(RATE))).shouldBeTrue()
      }
      (rig.writtenMicros.microseconds >= outputSlotTime(SLOTS - 2, FrameRate.of(RATE))).shouldBeTrue()
    }

  @Test
  fun `stop during a run waits out the step then cancels the writer and the reader`() =
    runTest {
      val rig = WriterSessionRig(written)
      val gate = StepGate { read, _ -> read == MID_RUN_READ }
      val session = rig.session(clockFrameRate = null, gate = gate)

      withContext(Dispatchers.Default) {
        session.drive()
        gate.held.await()
        val stopped = async { session.stop() }
        delay(HOLD)

        stopped.isCompleted shouldBe false
        rig.writer.status shouldBe AVAssetWriterStatusWriting
        rig.reader.status shouldBe AVAssetReaderStatusReading

        gate.release()
        stopped.await()

        rig.writer.status shouldBe AVAssetWriterStatusCancelled
        rig.reader.status shouldBe AVAssetReaderStatusCancelled
        rig.outcome.isCompleted shouldBe false

        val written = rig.writtenMicros
        delay(HOLD)
        rig.writtenMicros shouldBe written
      }
    }

  @Test
  fun `stop as the last sample drains finishes nothing`() =
    runTest {
      val rig = WriterSessionRig(written)
      val gate = StepGate { _, buffer -> buffer == null }
      val session = rig.session(clockFrameRate = null, gate = gate)

      withContext(Dispatchers.Default) {
        session.drive()
        gate.held.await()
        val stopped = async { session.stop() }
        delay(HOLD)
        gate.release()
        stopped.await()
      }

      rig.writer.status shouldBe AVAssetWriterStatusCancelled
      rig.outcome.isCompleted shouldBe false
    }

  @Test
  fun `stop before any sample moved and twice does not raise`() =
    runTest {
      val rig = WriterSessionRig(written)
      val session = rig.session(clockFrameRate = null)

      withContext(Dispatchers.Default) {
        session.stop()
        session.stop()
      }

      rig.writer.status shouldBe AVAssetWriterStatusCancelled
      rig.reader.status shouldBe AVAssetReaderStatusCancelled
      rig.writtenMicros shouldBe 0L
    }

  @Test
  fun `a ready callback behind a stop moves no sample`() =
    runTest {
      val rig = WriterSessionRig(written)
      val session = rig.session(clockFrameRate = null)
      val released = dispatch_semaphore_create(0)
      dispatch_async(rig.queue) {
        dispatch_semaphore_wait(released, dispatch_time(DISPATCH_TIME_NOW, GATE_LIMIT.inWholeNanoseconds))
      }

      withContext(Dispatchers.Default) {
        session.drive()
        val stopped = async { session.stop() }
        delay(HOLD)
        dispatch_semaphore_signal(released)
        stopped.await()
        delay(HOLD)
      }

      rig.writtenMicros shouldBe 0L
      rig.outcome.isCompleted shouldBe false
    }

  @Test
  fun `a stop that runs out of wait still cancels once the step comes out`() =
    runTest {
      val rig = WriterSessionRig(written)
      val gate = StepGate { read, _ -> read == MID_RUN_READ }
      val session = rig.session(clockFrameRate = null, gate = gate)

      withContext(Dispatchers.Default) {
        session.drive()
        gate.held.await()
        session.stop(wait = HOLD)

        rig.writer.status shouldBe AVAssetWriterStatusWriting
        rig.reader.status shouldBe AVAssetReaderStatusReading

        gate.release()
        dispatch_sync(rig.queue) {}
      }

      rig.writer.status shouldBe AVAssetWriterStatusCancelled
      rig.reader.status shouldBe AVAssetReaderStatusCancelled
    }

  @Test
  fun `a stop after the run finished leaves the finished file alone`() =
    runTest {
      val rig = WriterSessionRig(written)
      val session = rig.session(clockFrameRate = null)

      session.drive()
      rig.outcome.await() shouldBe WriterOutcome.Completed
      withContext(Dispatchers.Default) { session.stop() }

      rig.outcome.await() shouldBe WriterOutcome.Completed
      withClue("the finished file at $written is gone") {
        NSFileManager.defaultManager.fileExistsAtPath(written).shouldBeTrue()
      }
    }

  @Test
  fun `a stop during the finish waits for it and leaves the finished file alone`() =
    runTest {
      val rig = WriterSessionRig(written)
      val atReturn = CompletableDeferred<Pair<Boolean, AVAssetWriterStatus>>()

      withContext(Dispatchers.Default) {
        rig.driveThenAtFinish(this) { session ->
          session.stop()
          atReturn.complete(rig.outcome.isCompleted to rig.writer.status)
        }
        atReturn.await() shouldBe (true to AVAssetWriterStatusCompleted)
      }

      rig.outcome.await() shouldBe WriterOutcome.Completed
      withClue("the finished file at $written is gone") {
        NSFileManager.defaultManager.fileExistsAtPath(written).shouldBeTrue()
      }
    }

  @Test
  fun `a finish outlasting the wait is not cancelled and a discard leaves no file`() =
    runTest {
      val rig = WriterSessionRig(written)
      val destination = AvDestination(NSURL.fileURLWithPath(written), written, MediaOutput.File(written))
      val discarded = CompletableDeferred<Unit>()

      withContext(Dispatchers.Default) {
        rig.driveThenAtFinish(this) { session ->
          session.stop(wait = Duration.ZERO)
          destination.discard()
          discarded.complete(Unit)
        }
        discarded.await()
        rig.outcome.await() shouldBe WriterOutcome.Completed
        dispatch_sync(rig.queue) {}
      }

      rig.writer.status shouldBe AVAssetWriterStatusCompleted
      NSFileManager.defaultManager.fileExistsAtPath(written) shouldBe false
    }

  @Test
  fun `stop as a failed reader drains completes no outcome`() =
    runTest {
      val rig = WriterSessionRig(written)
      val gate = StepGate { _, buffer -> buffer == null }
      val session = rig.session(clockFrameRate = null, gate = gate, sessionReader = FailedReader(rig.asset))

      withContext(Dispatchers.Default) {
        session.drive()
        gate.held.await()
        val stopped = async { session.stop() }
        delay(HOLD)
        gate.release()
        stopped.await()
      }

      rig.writer.status shouldBe AVAssetWriterStatusCancelled
      rig.outcome.isCompleted shouldBe false
      rig.reported.shouldBeEmpty()
    }

  @Test
  fun `a rejected append fails the run with the writer's error`() =
    runTest {
      val rig = WriterSessionRig(written, LONG_CLIP)
      val rejecting = RejectedRead(at = MID_RUN_READ)
      val session = rig.session(clockFrameRate = null, read = rejecting::read)

      session.drive()
      val failed = rig.awaitFailure()

      failed.error shouldBe rig.reported.single()
      rig.reportedSides.single() shouldBe FailingSide.Writer
      rig.reportedErrors.single().shouldNotBeNull() shouldBe rig.writer.error
      rig.writer.status shouldBe AVAssetWriterStatusFailed
      rig.reader.status shouldBe AVAssetReaderStatusCancelled

      withContext(Dispatchers.Default) { session.stop() }

      rig.writer.status shouldBe AVAssetWriterStatusFailed
      rig.outcome.await() shouldBe failed
    }

  @Test
  fun `the other pump moves nothing once the writer failed the run`() =
    runTest {
      val rig = WriterSessionRig(written, LONG_CLIP)
      val rejecting = RejectedRead(at = MID_RUN_READ)
      var otherReads = 0
      val session =
        rig.session(
          clockFrameRate = null,
          read = rejecting::read,
          otherPump = { output ->
            otherReads++
            output.copyNextSampleBuffer()
          },
        )

      session.drive()
      val failed = rig.awaitFailure()

      withContext(Dispatchers.Default) {
        dispatch_sync(rig.queue) {}
        val seen = otherReads
        delay(HOLD)
        dispatch_sync(rig.queue) {}
        otherReads shouldBe seen
      }
      rig.reportedSides.single() shouldBe FailingSide.Writer
      rig.reader.status shouldBe AVAssetReaderStatusCancelled
      rig.outcome.await() shouldBe failed
    }

  @Test
  fun `a read that found the reader failed keeps the reader's reason`() =
    runTest {
      val rig = WriterSessionRig(written, LONG_CLIP)
      val failedReader = FailedReader(rig.asset)
      val session =
        rig.session(
          clockFrameRate = null,
          sessionReader = failedReader,
          read = { output ->
            failWriter(rig, output)
            null
          },
        )

      session.drive()
      rig.awaitFailure()

      rig.writer.status shouldBe AVAssetWriterStatusFailed
      rig.reportedSides.single() shouldBe FailingSide.Reader
      rig.reportedErrors.single() shouldBe failedReader.reason
    }

  @Test
  fun `a rejected append ahead of any empty read keeps the writer's reason`() =
    runTest {
      val rig = WriterSessionRig(written)
      val rejecting = RejectedRead(at = MID_RUN_READ)
      val session = rig.session(clockFrameRate = null, sessionReader = FailedReader(rig.asset), read = rejecting::read)

      session.drive()
      rig.awaitFailure()

      rig.reportedSides.single() shouldBe FailingSide.Writer
      rig.reportedErrors.single() shouldBe rig.writer.error
    }

  @Test
  fun `stop during a rejected append completes no outcome`() =
    runTest {
      val rig = WriterSessionRig(written, LONG_CLIP)
      val gate = StepGate { read, _ -> read == 0 }
      var writerFailed = false
      val session =
        rig.session(
          clockFrameRate = null,
          read = { output ->
            if (!writerFailed) failWriter(rig, output)
            writerFailed = true
            gate.read(output)
          },
        )

      withContext(Dispatchers.Default) {
        session.drive()
        gate.held.await()
        val stopped = async { session.stop() }
        delay(HOLD)
        gate.release()
        stopped.await()
        dispatch_sync(rig.queue) {}
      }

      rig.writer.status shouldBe AVAssetWriterStatusFailed
      rig.reader.status shouldBe AVAssetReaderStatusCancelled
      rig.outcome.isCompleted shouldBe false
      rig.reported.shouldBeEmpty()
    }

  @Test
  fun `a rejected append with the writer still writing fails the run with a named error`() =
    runTest {
      val rig = WriterSessionRig(written, LONG_CLIP)
      val session = rig.session(clockFrameRate = null, append = rejectingAt(MID_RUN_READ, rig))

      session.drive()
      val failed = rig.awaitFailure()

      val error = failed.error.shouldBeInstanceOf<FilmstripError.Underlying>()
      error.message shouldContain "reported no error"
      rig.reported.shouldBeEmpty()
      rig.writer.status shouldBe AVAssetWriterStatusCancelled
      rig.reader.status shouldBe AVAssetReaderStatusCancelled
      NSFileManager.defaultManager.fileExistsAtPath(written) shouldBe false
    }

  @Test
  fun `stop ahead of a rejected append with the writer still writing completes no outcome`() =
    runTest {
      val rig = WriterSessionRig(written, LONG_CLIP)
      val gate = StepGate { read, _ -> read == MID_RUN_READ }
      val session = rig.session(clockFrameRate = null, gate = gate, append = rejectingAt(MID_RUN_READ, rig))

      withContext(Dispatchers.Default) {
        session.drive()
        gate.held.await()
        val stopped = async { session.stop() }
        delay(HOLD)
        gate.release()
        stopped.await()
      }

      rig.writer.status shouldBe AVAssetWriterStatusCancelled
      rig.reader.status shouldBe AVAssetReaderStatusCancelled
      rig.outcome.isCompleted shouldBe false
      rig.reported.shouldBeEmpty()
    }

  private fun rejectingAt(
    at: Int,
    rig: WriterSessionRig,
  ): (CMSampleBufferRef) -> Boolean {
    var appends = 0
    return { buffer -> if (appends++ == at) false else rig.input.appendSampleBuffer(buffer) }
  }

  private suspend fun WriterSessionRig.driveThenAtFinish(
    scope: CoroutineScope,
    atFinish: suspend (WriterSession) -> Unit,
  ) {
    lateinit var session: WriterSession
    session =
      session(
        clockFrameRate = null,
        read = { output ->
          output.copyNextSampleBuffer().also { buffer ->
            if (buffer == null) {
              dispatch_async(queue) { scope.launch(start = CoroutineStart.UNDISPATCHED) { atFinish(session) } }
            }
          }
        },
      )
    session.drive()
  }

  private companion object {
    const val RATE = 30
    const val SLOTS = 15L
    val HOLD = 100.milliseconds
  }
}
