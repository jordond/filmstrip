package dev.jordond.filmstrip.media

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.alloc
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.io.buffered
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem
import kotlinx.io.files.SystemTemporaryDirectory
import kotlinx.io.readByteArray
import platform.posix.chmod
import platform.posix.lstat
import platform.posix.stat
import platform.posix.symlink
import kotlin.random.Random
import kotlin.test.AfterTest
import kotlin.test.Test

@OptIn(ExperimentalForeignApi::class)
class PrivateDirectoryAppleTest {
  private val shared = Path(SystemTemporaryDirectory, "private-directory-test-${Random.nextLong().toULong()}")
  private val root = Path(shared, "root")
  private val bytes = byteArrayOf(0x01, 0x02, 0x03)

  @AfterTest
  fun removeShared() {
    deleteRecursively(shared)
  }

  private fun deleteRecursively(path: Path) {
    if (entryAt(path)?.kind == MediaBytesEntryKind.Directory) SystemFileSystem.list(path).forEach(::deleteRecursively)
    removeEntry(path)
  }

  private fun modeOf(path: Path): Int =
    memScoped {
      val status = alloc<stat>()
      (lstat(path.toString(), status.ptr) == 0) shouldBe true
      status.st_mode.toInt() and PERMISSION_BITS
    }

  private fun make(
    path: Path,
    mode: Int,
  ) {
    SystemFileSystem.createDirectories(path)
    (chmod(path.toString(), mode.toUShort()) == 0) shouldBe true
  }

  private fun write(at: Path = root): String = MediaBytesFile.fileFor(at.toString(), bytes, "mp4")

  @Test
  fun `every directory made for the files is for the owner alone`() {
    val file = Path(write())

    val own = file.parent!!
    val parent = own.parent!!
    listOf(own, parent, root, shared).forEach { modeOf(it) shouldBe OWNER_ONLY }
  }

  @Test
  fun `a directory anybody else can reach is refused and left as it was`() {
    write()
    val parent = Path(root, "filmstrip-private-media")
    val own = Path(parent, currentProcessId().toString())

    listOf(parent, own).forEach { directory ->
      listOf(0b111_101_101, 0b111_010_000, 0b111_000_001).forEach { mode ->
        (chmod(directory.toString(), mode.toUShort()) == 0) shouldBe true

        shouldThrow<MediaBytesFileFailure> { write() }.message shouldContain "other users"

        modeOf(directory) shouldBe mode
      }
      (chmod(directory.toString(), OWNER_ONLY.toUShort()) == 0) shouldBe true
    }
  }

  @Test
  fun `a root that already exists is used as it is`() {
    make(root, 0b111_101_101)

    write()

    modeOf(root) shouldBe 0b111_101_101
  }

  @Test
  fun `a link where the directory should be is refused`() {
    SystemFileSystem.createDirectories(Path(shared, "elsewhere"))
    SystemFileSystem.createDirectories(root)
    (symlink(Path(shared, "elsewhere").toString(), Path(root, "filmstrip-private-media").toString()) == 0) shouldBe true

    shouldThrow<MediaBytesFileFailure> { write() }.message shouldContain "not a real directory"
  }

  private fun plant(
    path: Path,
    content: ByteArray,
  ) {
    SystemFileSystem.createDirectories(path.parent!!)
    SystemFileSystem.sink(path).buffered().use { it.write(content) }
  }

  @Test
  fun `a directory an older version left open is never used`() {
    val legacy = Path(root, "filmstrip-media-bytes")
    val planted = Path(legacy, currentProcessId().toString(), Path(write()).name)
    make(root, OWNER_ONLY)
    make(legacy, 0b111_101_101)
    plant(planted, byteArrayOf(0x66))

    val file = Path(write())

    file.parent!!.parent!!.name shouldBe "filmstrip-private-media"
    SystemFileSystem.source(file).buffered().use { it.readByteArray().toList() } shouldBe bytes.toList()
    SystemFileSystem.source(planted).buffered().use { it.readByteArray().toList() } shouldBe listOf<Byte>(0x66)
  }

  @Test
  fun `the sweep of the older directory removes only dead entries of the user and then itself`() {
    val legacy = Path(root, "filmstrip-media-bytes")
    make(root, OWNER_ONLY)
    plant(Path(legacy, DEAD_PROCESS, "left.mp4"), bytes)
    plant(Path(legacy, currentProcessId().toString(), "live.mp4"), bytes)

    write()

    (entryAt(Path(legacy, DEAD_PROCESS)) == null) shouldBe true
    (entryAt(Path(legacy, currentProcessId().toString(), "live.mp4")) != null) shouldBe true

    val second = Path(shared, "second")
    val gone = Path(second, "filmstrip-media-bytes")
    plant(Path(gone, DEAD_PROCESS, "left.mp4"), bytes)
    make(second, OWNER_ONLY)
    write(second)

    (entryAt(gone) == null) shouldBe true
  }

  private companion object {
    const val DEAD_PROCESS = "2147483000"
    const val OWNER_ONLY = 0b111_000_000
    const val PERMISSION_BITS = 0b111_111_111
  }
}
