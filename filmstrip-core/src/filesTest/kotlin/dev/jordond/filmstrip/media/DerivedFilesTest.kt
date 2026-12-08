package dev.jordond.filmstrip.media

import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.kotest.matchers.string.shouldEndWith
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.io.Sink
import kotlinx.io.buffered
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem
import kotlinx.io.files.SystemTemporaryDirectory
import kotlinx.io.readByteArray
import kotlin.concurrent.atomics.AtomicInt
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.concurrent.atomics.incrementAndFetch
import kotlin.random.Random
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.time.Duration.Companion.milliseconds

@OptIn(ExperimentalAtomicApi::class)
class DerivedFilesTest {
  private val root = Path(SystemTemporaryDirectory, "derived-files-test-${Random.nextLong().toULong()}")
  private val leases = mutableListOf<DerivedLease>()

  init {
    ensurePrivateDirectory(root)
  }

  @AfterTest
  fun removeRoot() {
    leases.forEach { it.close() }
    deleteRecursively(root)
  }

  private fun deleteRecursively(path: Path) {
    if (entryAt(path)?.kind == MediaBytesEntryKind.Directory) {
      SystemFileSystem.list(path).forEach(::deleteRecursively)
    }
    removeEntry(path)
  }

  private val processDirectory get() = Path(root, "filmstrip-private-media", currentProcessId().toString())

  private fun exists(lease: DerivedLease): Boolean = entryAt(Path(lease.path))?.kind == MediaBytesEntryKind.File

  private fun read(path: String): ByteArray = SystemFileSystem.source(Path(path)).buffered().use { it.readByteArray() }

  private suspend fun lease(
    key: String = "key",
    family: String? = null,
    budget: Long = ROOMY,
    onWrite: suspend (Sink) -> Unit = { it.write(OTHER) },
  ): DerivedLease =
    MediaBytesFile.leaseDerivedFile(root.toString(), key, "mp4", family, budget, onWrite).also { leases += it }

  @Test
  fun `a derived file lands in the process directory`() =
    runTest {
      val file = lease()

      Path(file.path).parent shouldBe processDirectory
      file.path shouldEndWith ".mp4"
      read(file.path).toList() shouldBe OTHER.toList()
    }

  @Test
  fun `a derived file is reused for the same key`() =
    runTest {
      var writes = 0
      val first = lease { writes++ }
      val second = lease { writes++ }

      second.path shouldBe first.path
      writes shouldBe 1
      lease("other") { it.write(OTHER) }.path shouldNotBe first.path
    }

  @Test
  fun `a derived file is written again after it is deleted`() =
    runTest {
      var writes = 0
      val first = lease { writes++ }
      SystemFileSystem.delete(Path(first.path))

      lease { writes++ }.path shouldBe first.path
      writes shouldBe 2
    }

  @Test
  fun `an existing derived file is claimed without writing and is null before it is made`() =
    runTest {
      val root = root.toString()
      MediaBytesFile.leaseExistingDerivedFile(root, "key", "mp4").shouldBeNull()

      val made = lease()
      val found = MediaBytesFile.leaseExistingDerivedFile(root, "key", "mp4")

      found?.path shouldBe made.path
      MediaBytesFile.leaseExistingDerivedFile(root, "other", "mp4").shouldBeNull()
      found?.close()
    }

  @Test
  fun `a failing write leaves no partial file`() =
    runTest {
      var failed = false
      try {
        lease {
          it.write(OTHER)
          error("broken")
        }
      } catch (_: IllegalStateException) {
        failed = true
      }

      failed shouldBe true
      SystemFileSystem.list(processDirectory).toList().shouldBeEmpty()
    }

  @Test
  fun `a cancelled waiter returns without the file`() =
    runTest {
      val release = CompletableDeferred<Unit>()
      val started = CompletableDeferred<Unit>()
      var waiterWrote = false
      val holder =
        launch(Dispatchers.Default) {
          lease {
            started.complete(Unit)
            release.await()
            it.write(OTHER)
          }
        }
      started.await()
      val waiter = launch(Dispatchers.Default) { lease { waiterWrote = true } }
      withContext(Dispatchers.Default) { delay(WRITE_WINDOW) }
      waiter.cancelAndJoin()
      release.complete(Unit)
      holder.join()

      waiterWrote shouldBe false
      SystemFileSystem.list(processDirectory).toList().size shouldBe 1
    }

  @Test
  fun `a file with a claim on it stays and the last claim to close keeps it as the newest`() =
    runTest {
      val first = lease(budget = NOTHING_KEPT)
      val second = lease(budget = NOTHING_KEPT)

      first.close()
      exists(second) shouldBe true

      second.close()
      exists(second) shouldBe true
    }

  @Test
  fun `a file bigger than the budget survives its release and goes when a newer one is released`() =
    runTest {
      val big = lease("big", budget = SMALL_BUDGET) { it.write(OTHER) }
      big.close()

      exists(big) shouldBe true

      val newer = lease("newer", budget = SMALL_BUDGET) { it.write(OTHER) }
      newer.close()

      exists(big) shouldBe false
      exists(newer) shouldBe true
    }

  @Test
  fun `closing one claim twice gives back one claim`() =
    runTest {
      val first = lease(budget = NOTHING_KEPT)
      val second = lease(budget = NOTHING_KEPT)

      first.close()
      first.close()

      exists(second) shouldBe true
    }

  @Test
  fun `an unheld file inside the budget is kept and claimed again without writing`() =
    runTest {
      var writes = 0
      val first =
        lease {
          writes++
          it.write(OTHER)
        }
      first.close()

      exists(first) shouldBe true
      lease { writes++ }.path shouldBe first.path
      writes shouldBe 1
    }

  @Test
  fun `over budget the oldest unheld file goes first and the newer ones stay`() =
    runTest {
      val budget = OTHER.size.toLong()
      val oldest = lease("a", budget = budget)
      val middle = lease("b", budget = budget)
      val newest = lease("c", budget = budget)

      oldest.close()
      middle.close()
      exists(oldest) shouldBe true

      newest.close()

      exists(oldest) shouldBe false
      exists(middle) shouldBe true
      exists(newest) shouldBe true
    }

  @Test
  fun `a held file survives budget pressure`() =
    runTest {
      val older = lease("older", budget = NOTHING_KEPT)
      val held = lease("held", budget = NOTHING_KEPT)
      val newer = lease("newer", budget = NOTHING_KEPT)

      older.close()
      newer.close()

      exists(older) shouldBe false
      exists(held) shouldBe true
      exists(newer) shouldBe true
    }

  @Test
  fun `files released newest first drop in the order they were released`() =
    runTest {
      val budget = OTHER.size.toLong()
      val first = lease("a", budget = budget)
      val second = lease("b", budget = budget)
      val third = lease("c", budget = budget)

      third.close()
      second.close()
      first.close()

      exists(third) shouldBe false
      exists(second) shouldBe true
      exists(first) shouldBe true
    }

  @Test
  fun `a big file released first goes before the small ones released after it`() =
    runTest {
      val big = lease("big", budget = MIXED_BUDGET) { it.write(ByteArray(BIG)) }
      val small = lease("small", budget = MIXED_BUDGET) { it.write(ByteArray(SMALL)) }
      val smaller = lease("smaller", budget = MIXED_BUDGET) { it.write(ByteArray(SMALL)) }

      big.close()
      small.close()
      smaller.close()

      exists(big) shouldBe false
      exists(small) shouldBe true
      exists(smaller) shouldBe true
    }

  @Test
  fun `a small file released first goes with a big one when both are older than the newest`() =
    runTest {
      val small = lease("small", budget = MIXED_BUDGET) { it.write(ByteArray(SMALL)) }
      val big = lease("big", budget = MIXED_BUDGET) { it.write(ByteArray(BIG)) }
      val newest = lease("newest", budget = MIXED_BUDGET) { it.write(ByteArray(SMALL)) }

      small.close()
      big.close()
      newest.close()

      exists(small) shouldBe false
      exists(big) shouldBe false
      exists(newest) shouldBe true
    }

  @Test
  fun `a stale file claimed again is no longer stale and its replacement is`() =
    runTest {
      val first = lease("url#1", family = "url")
      val second = lease("url#2", family = "url")
      val again = lease("url#1", family = "url")

      first.close()
      again.close()
      exists(first) shouldBe true

      second.close()

      exists(second) shouldBe false
      exists(first) shouldBe true
    }

  @Test
  fun `claims racing releases never lose a held file`() =
    runTest {
      val lost = AtomicInt(0)
      withContext(Dispatchers.Default) {
        (1..CONCURRENT_CALLS)
          .map { worker ->
            async {
              repeat(RACES) { round ->
                val key = "race-${(worker + round) % 2}"
                val claim =
                  MediaBytesFile.leaseDerivedFile(root.toString(), key, "mp4", null, NOTHING_KEPT) {
                    it.write(OTHER)
                  }
                if (!exists(claim)) lost.incrementAndFetch()
                claim.close()
              }
            }
          }.awaitAll()
      }

      lost.load() shouldBe 0
      SystemFileSystem.list(processDirectory).toList().size shouldBe 1
    }

  @Test
  fun `releasing with a file that can't be read does not throw and still trims the rest`() =
    runTest {
      val directory = Path(root, "odd")
      SystemFileSystem.createDirectories(directory)
      val file = Path(directory, "x.mp4")
      SystemFileSystem.sink(file).buffered().use { it.write(OTHER) }
      DerivedFiles.register(file, null, ROOMY).close()
      val older = lease("older", budget = ROOMY)
      older.close()
      deleteRecursively(directory)
      SystemFileSystem.sink(directory).buffered().use { it.write(OTHER) }

      val newer = lease("newer", budget = NOTHING_KEPT)
      newer.close()

      exists(older) shouldBe false
      exists(newer) shouldBe true
      DerivedFiles.hold(file.toString()).shouldBeNull()
    }

  @Test
  fun `a changed validator drops the stale file once nothing holds it`() =
    runTest {
      val stale = lease("url#first", family = "url")
      val fresh = lease("url#second", family = "url")

      exists(stale) shouldBe true
      stale.close()

      exists(stale) shouldBe false
      exists(fresh) shouldBe true
    }

  @Test
  fun `a changed validator drops an unheld stale file at once`() =
    runTest {
      val stale = lease("url#first", family = "url")
      stale.close()
      exists(stale) shouldBe true

      val fresh = lease("url#second", family = "url")

      exists(stale) shouldBe false
      exists(fresh) shouldBe true
    }

  @Test
  fun `the same family under another root is not stale`() =
    runTest {
      val elsewhere = Path(SystemTemporaryDirectory, "derived-files-other-${Random.nextLong().toULong()}")
      try {
        val here = lease("url#1", family = "url")
        here.close()
        val there =
          MediaBytesFile
            .leaseDerivedFile(elsewhere.toString(), "url#2", "mp4", "url", ROOMY) { it.write(OTHER) }
            .also { leases += it }

        exists(here) shouldBe true
        exists(there) shouldBe true
      } finally {
        leases.forEach { it.close() }
        deleteRecursively(elsewhere)
      }
    }

  @Test
  fun `another family is not stale`() =
    runTest {
      val first = lease("one#1", family = "one")
      val second = lease("two#1", family = "two")

      first.close()

      exists(first) shouldBe true
      exists(second) shouldBe true
    }

  @Test
  fun `concurrent claims of one key write once and share the file`() =
    runTest {
      val writes = AtomicInt(0)
      val claims =
        withContext(Dispatchers.Default) {
          (1..CONCURRENT_CALLS)
            .map {
              async {
                lease(budget = NOTHING_KEPT) {
                  writes.incrementAndFetch()
                  delay(WRITE_WINDOW)
                  it.write(OTHER)
                }
              }
            }.awaitAll()
        }

      writes.load() shouldBe 1
      claims.map { it.path }.toSet().size shouldBe 1

      claims.dropLast(1).forEach { it.close() }
      exists(claims.last()) shouldBe true

      claims.last().close()
      exists(claims.last()) shouldBe true
    }

  private companion object {
    val OTHER = byteArrayOf(0x01, 0x02, 0x03, 0x04, 0x05, 0x06)
    const val CONCURRENT_CALLS = 4
    const val RACES = 60
    const val SMALL = 2
    const val BIG = 10
    const val MIXED_BUDGET = 8L
    const val SMALL_BUDGET = 2L
    const val NOTHING_KEPT = 0L
    const val ROOMY = 1024L * 1024
    val WRITE_WINDOW = 200.milliseconds
  }
}
