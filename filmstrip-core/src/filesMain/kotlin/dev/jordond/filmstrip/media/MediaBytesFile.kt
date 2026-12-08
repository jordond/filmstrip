package dev.jordond.filmstrip.media

import dev.jordond.filmstrip.InternalFilmstripApi
import kotlinx.io.IOException
import kotlinx.io.Sink
import kotlinx.io.buffered
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem
import kotlin.concurrent.atomics.AtomicReference
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.random.Random

/**
 * Where a buffer a caller handed over is written so a platform reader can open it as a file.
 *
 * A file is named after a digest of the bytes it holds, so a probe, an export and a preview seek of one buffer all land
 * on one path and the buffer is written once. A backend supplies only the root directory.
 *
 * Nothing is ever read from the directory an older version used. Its entries of dead processes that belong to the user
 * are deleted, and the directory goes once empty.
 *
 * Files live in a directory of their own for each process, under `filmstrip-private-media` in the root. A path handed
 * out is never deleted while its process runs, so a buffer holds its size on disk until then. A file made from another
 * source, which [leaseDerivedFile] writes, is deleted once nothing holds a claim on it, except the newest unheld file
 * and as many older ones as fit in the budget of unheld files. The first use in a process removes the directories of
 * processes that are gone and leaves those of processes still running alone. A file the OS purged is written again on
 * the next [fileFor], because existence and size are checked on every call. A file only counts as already written when
 * it is a regular file of the user's own, so a link at its name is replaced and never read through.
 *
 * [fileFor] blocks its thread for the write, and for another thread's write of the same buffer, so a suspending caller
 * runs it on `Dispatchers.IO`.
 */
@InternalFilmstripApi
public object MediaBytesFile {
  /**
   * The path under [root] holding [source]'s bytes, named for the container [containerExtensionOf] reads.
   *
   * The digest is worked out once for each [source], so calling this again only costs a look at the file.
   *
   * @throws MediaBytesFileFailure when the directory or the file could not be written, or the directory can't be
   * trusted.
   */
  public fun fileFor(
    root: String,
    source: MediaSource.Bytes,
  ): String {
    val bytes = source.unsafeBytes()
    val digest = source.memoizedDigest ?: digestOf(bytes).also { source.memoizedDigest = it }
    return write(root, bytes, digest, containerExtensionOf(bytes, source.hint))
  }

  /**
   * The path under [root] holding [bytes], written under [extension] if it is not there already.
   *
   * @throws MediaBytesFileFailure when the directory or the file could not be written.
   */
  public fun fileFor(
    root: String,
    bytes: ByteArray,
    extension: String,
  ): String = write(root, bytes, digestOf(bytes), extension)

  /**
   * A claim on the file another reader made from the source named by [key], written by [write] under [extension] if it
   * is not there already.
   *
   * The file sits in the same directory of its own for each process as the files [fileFor] writes, under a name taken
   * from a digest of [key], so every caller of one key in a process reads one file. It is written to a partial file
   * and moved into place, so a file at the path is whole. The file lasts while any claim on it is open, and afterwards
   * only as the newest unheld file or within the [budget] of the older unheld files, oldest dropped first.
   *
   * A caller of a key another caller is writing waits for it in a way its own cancellation ends. [write] runs once at
   * a time for each key, and a failure or cancellation inside it leaves no file behind.
   *
   * @param key What the file was made from, such as an absolute path with its size and modification time.
   * @param family What [key] is a version of, such as the path or the URL. A file of another key in the same family is
   * stale once a claim is made on this one, and is deleted when its last claim closes.
   * @param budget The most bytes of older unheld files to keep once this file's last claim closes.
   * @param write Writes the file's bytes to the sink it is given.
   * @throws IOException when the directory or the file could not be written.
   */
  public suspend fun leaseDerivedFile(
    root: String,
    key: String,
    extension: String,
    family: String?,
    budget: Long,
    write: suspend (Sink) -> Unit,
  ): DerivedLease = leaseDerivedFileFromScratch(root, key, extension, family, budget) { sink, _ -> write(sink) }

  /**
   * The claim [leaseDerivedFile] makes, written by [write] with a scratch file it may fill first.
   *
   * The scratch file sits beside the partial one, is not created by this call and is deleted when [write] ends,
   * whether it returned or failed. A source that can only be read from a file, such as a download, lands there.
   *
   * @param write Writes the file's bytes to the sink it is given, reading from the scratch path if it needs one.
   * @throws IOException when the directory or the file could not be written.
   */
  public suspend fun leaseDerivedFileFromScratch(
    root: String,
    key: String,
    extension: String,
    family: String?,
    budget: Long,
    write: suspend (Sink, Path) -> Unit,
  ): DerivedLease {
    val file = derivedPathFor(root, key, extension)
    val name = file.toString()
    DerivedFiles.hold(name)?.let { return it }
    return derived.withLock(name) {
      DerivedFiles.hold(name) ?: run {
        writeDerived(file, write)
        DerivedFiles.register(file, family?.let { "${file.parent}:$it" }, budget)
      }
    }
  }

  /**
   * A claim on the file [leaseDerivedFile] made for [key] under [extension] when it is still there, or null.
   *
   * It never writes and never waits, so a caller that can't suspend uses it to find a file a suspending caller made.
   */
  public fun leaseExistingDerivedFile(
    root: String,
    key: String,
    extension: String,
  ): DerivedLease? = DerivedFiles.hold(derivedPathFor(root, key, extension).toString())

  private fun derivedPathFor(
    root: String,
    key: String,
    extension: String,
  ): Path = Path(processDirectory(root), "${digestOf(key.encodeToByteArray())}.$extension")

  private suspend fun writeDerived(
    file: Path,
    write: suspend (Sink, Path) -> Unit,
  ) {
    val suffix = Random.nextLong().toULong().toString(HEX)
    val partial = Path("$file.$suffix$PARTIAL_SUFFIX")
    val scratch = Path("$file.$suffix$SCRATCH_SUFFIX")
    try {
      SystemFileSystem.sink(partial).buffered().use { write(it, scratch) }
      moveOnto(partial, file)
    } finally {
      SystemFileSystem.delete(partial, mustExist = false)
      SystemFileSystem.delete(scratch, mustExist = false)
    }
  }

  internal fun write(
    root: String,
    bytes: ByteArray,
    digest: String,
    extension: String,
    writer: (ByteArray, Path) -> Unit = ::writeWhole,
  ): String =
    try {
      val file = Path(processDirectory(root), "$digest.$extension")
      writes.withLock(file.toString()) {
        if (entryAt(file)?.isWholeFile(bytes.size.toLong()) != true) writer(bytes, file)
      }
      file.toString()
    } catch (failure: Exception) {
      throw MediaBytesFileFailure(MediaSource.ofOwnedBytes(bytes).describe(), failure.message, failure)
    }

  private fun writeWhole(
    bytes: ByteArray,
    file: Path,
  ) {
    val partial = Path("$file.${Random.nextLong().toULong().toString(HEX)}$PARTIAL_SUFFIX")
    try {
      SystemFileSystem.sink(partial).buffered().use { it.write(bytes) }
      moveOnto(partial, file)
    } finally {
      SystemFileSystem.delete(partial, mustExist = false)
    }
  }

  private fun processDirectory(root: String): Path {
    val parent = Path(root, DIRECTORY)
    ensureRootDirectory(Path(root))
    ensurePrivateDirectory(parent)
    sweepOnce(parent)
    val directory = Path(parent, currentProcessId().toString())
    ensurePrivateDirectory(directory)
    return directory
  }

  @OptIn(ExperimentalAtomicApi::class)
  private fun sweepOnce(parent: Path) {
    val key = parent.toString()
    while (true) {
      val seen = swept.load()
      if (key in seen) return
      if (swept.compareAndSet(seen, seen + key)) break
    }
    sweep(parent)
    parent.parent?.let { sweepLegacy(Path(it, LEGACY_DIRECTORY)) }
  }

  private fun sweepLegacy(legacy: Path) {
    ignoringFailure {
      val entry = entryAt(legacy)
      if (entry?.kind != MediaBytesEntryKind.Directory || !entry.ownedByUser) return
      val own = currentProcessId()
      SystemFileSystem.list(legacy).forEach { child ->
        ignoringFailure {
          if (!isHeld(child.name, own) && entryAt(child)?.ownedByUser == true) deleteEntry(child)
        }
      }
      if (SystemFileSystem.list(legacy).isEmpty()) removeEntry(legacy)
    }
  }

  private fun sweep(parent: Path) {
    val own = currentProcessId()
    ignoringFailure {
      if (entryAt(parent)?.kind != MediaBytesEntryKind.Directory) return
      SystemFileSystem.list(parent).forEach { entry ->
        ignoringFailure { if (!isHeld(entry.name, own)) deleteEntry(entry) }
      }
    }
  }

  private fun isHeld(
    name: String,
    own: Int,
  ): Boolean {
    val id = name.toIntOrNull() ?: return false
    return id > 0 && (id == own || isProcessRunning(id))
  }

  private fun deleteEntry(entry: Path) {
    ignoringFailure {
      if (entryAt(entry)?.kind == MediaBytesEntryKind.Directory) SystemFileSystem.list(entry).forEach(::deleteEntry)
      removeEntry(entry)
    }
  }

  private inline fun ignoringFailure(block: () -> Unit) {
    try {
      block()
    } catch (_: IOException) {
      return
    }
  }

  internal fun digestOf(bytes: ByteArray): String =
    sha256Of(bytes)
      .take(NAME_BYTES)
      .joinToString("") { byte -> byte.toUByte().toString(HEX).padStart(2, '0') }

  private val writes = KeyedLocks()

  private val derived = KeyedMutexes()

  @OptIn(ExperimentalAtomicApi::class)
  private val swept = AtomicReference<Set<String>>(emptySet())

  private const val DIRECTORY = "filmstrip-private-media"

  private const val LEGACY_DIRECTORY = "filmstrip-media-bytes"

  private const val PARTIAL_SUFFIX = ".partial"

  private const val SCRATCH_SUFFIX = ".scratch"

  private const val NAME_BYTES = 16

  private const val HEX = 16
}

/**
 * Thrown when a buffer could not be written to a file a platform reader can open.
 *
 * Its message is the one every backend reports, whether it surfaces as a probe failure or as a lowering failure.
 *
 * @property source The buffer that could not be written, as an error message names it.
 * @param reason What the file system said, if it said anything.
 * @param cause The failure underneath.
 */
@InternalFilmstripApi
public class MediaBytesFileFailure(
  public val source: String,
  reason: String?,
  cause: Throwable? = null,
) : Exception("An in-memory source is written to a temporary file before it is read, and that failed: $reason", cause) {
  /**
   * The message every backend reports, never null.
   */
  override val message: String
    get() = super.message.orEmpty()
}
