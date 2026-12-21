package dev.jordond.filmstrip.media3.internal.bounds

import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.transform.internal.KeyAsk
import dev.jordond.filmstrip.transform.internal.SyncNeighbours
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withTimeout
import java.util.concurrent.CountDownLatch
import kotlin.test.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

class Media3SyncReaderTest {
  private val source = MediaSource.Path("/clip.mp4")
  private val ask = KeyAsk(Duration.ZERO, Duration.ZERO, Duration.ZERO)

  private class FakeExtractor(
    val answers: Boolean,
  ) : KeyExtractor {
    val asked = CompletableDeferred<Unit>()
    val released = CompletableDeferred<Unit>()

    override suspend fun neighbours(ask: KeyAsk): SyncNeighbours? {
      asked.complete(Unit)
      if (!answers) awaitCancellation()
      return SyncNeighbours(before = Duration.ZERO, after = null)
    }

    override fun release() {
      released.complete(Unit)
    }
  }

  private class BlockingExtractor : KeyExtractor {
    val asked = CompletableDeferred<Unit>()
    val released = CompletableDeferred<Unit>()
    val unblock = CountDownLatch(1)

    override suspend fun neighbours(ask: KeyAsk): SyncNeighbours? {
      asked.complete(Unit)
      unblock.await()
      return SyncNeighbours(before = null, after = null)
    }

    override fun release() {
      released.complete(Unit)
    }
  }

  private class ClosingBeforeUnlock(
    private val inner: Mutex,
    private val close: () -> Unit,
  ) : Mutex by inner {
    var closed = false

    override fun unlock(owner: Any?) {
      if (!closed) {
        closed = true
        close()
      }
      inner.unlock(owner)
    }
  }

  @Test
  fun `closing behind a read that never answers releases its extractor`() =
    runBlocking<Unit>(Dispatchers.Default) {
      val extractor = FakeExtractor(answers = false)
      val reader = Media3SyncReader { extractor }
      val read = async { reader.read(source, ask) }
      withTimeout(HANG_GUARD) { extractor.asked.await() }

      reader.close()

      withTimeout(HANG_GUARD) { extractor.released.await() }
      read.cancel()
    }

  @Test
  fun `closing an idle reader releases the extractor it holds`() =
    runBlocking<Unit>(Dispatchers.Default) {
      val extractor = FakeExtractor(answers = true)
      val reader = Media3SyncReader { extractor }
      reader.read(source, ask)?.before shouldBe Duration.ZERO

      reader.close()

      withTimeout(HANG_GUARD) { extractor.released.await() }
    }

  @Test
  fun `closing behind a read that blocks and ignores cancellation releases its extractor`() =
    runBlocking<Unit>(Dispatchers.Default) {
      val extractor = BlockingExtractor()
      val reader = Media3SyncReader { extractor }
      val read = async { reader.read(source, ask) }
      withTimeout(HANG_GUARD) { extractor.asked.await() }

      reader.close()
      extractor.unblock.countDown()

      withTimeout(HANG_GUARD) { extractor.released.await() }
      read.cancel()
    }

  @Test
  fun `closing after the holder checked the flag and before it unlocks still releases its extractor`() =
    runBlocking<Unit>(Dispatchers.Default) {
      val extractor = FakeExtractor(answers = true)
      lateinit var reader: Media3SyncReader
      val lock = ClosingBeforeUnlock(Mutex()) { reader.close() }
      reader = Media3SyncReader({ extractor }, lock)

      reader.read(source, ask)

      lock.closed shouldBe true
      withTimeout(HANG_GUARD) { extractor.released.await() }
    }

  @Test
  fun `a closed reader reads nothing`() =
    runBlocking<Unit>(Dispatchers.Default) {
      val extractor = FakeExtractor(answers = true)
      val reader = Media3SyncReader { extractor }
      reader.close()

      reader.read(source, ask).shouldBeNull()
      extractor.asked.isCompleted shouldBe false
    }

  private companion object {
    val HANG_GUARD = 10.seconds
  }
}
