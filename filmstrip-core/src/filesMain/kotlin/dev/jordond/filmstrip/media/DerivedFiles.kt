package dev.jordond.filmstrip.media

import dev.jordond.filmstrip.InternalFilmstripApi
import kotlinx.io.IOException
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem
import kotlin.concurrent.atomics.AtomicInt
import kotlin.concurrent.atomics.ExperimentalAtomicApi

/**
 * The most bytes of older derived files kept on disk with nobody reading them, so a source opened again soon does not
 * have to be made again.
 *
 * The file released last is kept whatever its size and does not count against this.
 */
@InternalFilmstripApi
public val UNHELD_DERIVED_FILE_BYTES_KEPT: Long = 2L * 1024 * 1024 * 1024

/**
 * A claim on a derived file, which stays on disk until every claim on it is closed.
 *
 * Closing a claim more than once counts once. A file with a claim on it is never deleted. Once its last claim closes
 * the file is the newest of the unheld files, which is always kept, and the older unheld files are deleted oldest first
 * until they fit in the budget.
 *
 * @property path The derived file the claim holds.
 */
@InternalFilmstripApi
@OptIn(ExperimentalAtomicApi::class)
public class DerivedLease internal constructor(
  public val path: String,
  private val onRelease: () -> Unit,
) : AutoCloseable {
  private val released = AtomicInt(0)

  /**
   * Gives the claim back.
   */
  override fun close() {
    if (released.compareAndSet(0, 1)) onRelease()
  }
}

internal object DerivedFiles {
  private class Entry(
    val path: Path,
    val family: String?,
    var size: Long,
    var budget: Long,
  ) {
    var holders = 0
    var stale = false
    var releasedAt = 0L
  }

  private val guard = KeyedLocks()
  private val entries = HashMap<String, Entry>()
  private var clock = 0L

  fun hold(name: String): DerivedLease? =
    locked {
      val entry = entries[name]
      if (entry == null || !isWhole(entry)) null else claim(entry)
    }

  fun register(
    file: Path,
    family: String?,
    budget: Long,
  ): DerivedLease =
    locked {
      val size = entryAt(file)?.size ?: 0L
      val entry = entries.getOrPut(file.toString()) { Entry(file, family, size, budget) }
      entry.size = size
      entry.budget = budget
      claim(entry)
    }

  private fun claim(entry: Entry): DerivedLease {
    entry.holders++
    entry.stale = false
    if (entry.family != null) {
      entries.values
        .filter { it !== entry && it.family == entry.family }
        .forEach { if (it.holders == 0) drop(it) else it.stale = true }
    }
    return DerivedLease(entry.path.toString()) { release(entry) }
  }

  private fun release(entry: Entry) {
    locked {
      entry.holders--
      if (entry.holders == 0) {
        if (entry.stale) drop(entry) else entry.releasedAt = ++clock
        trim(entry.budget)
      }
    }
  }

  private fun trim(budget: Long) {
    val unheld =
      entries.values
        .filter { it.holders == 0 }
        .filter { entry ->
          val whole =
            try {
              entryAt(entry.path)?.isWholeFile(entry.size) == true
            } catch (_: IOException) {
              return@filter false
            }
          if (!whole) entries.remove(entry.path.toString())
          whole
        }.sortedBy { it.releasedAt }
    val newest = unheld.lastOrNull() ?: return
    var total = unheld.sumOf { it.size } - newest.size
    for (entry in unheld) {
      if (entry === newest || total <= budget) break
      total -= entry.size
      drop(entry)
    }
  }

  private fun isWhole(entry: Entry): Boolean =
    try {
      entryAt(entry.path)?.isWholeFile(entry.size) == true
    } catch (_: IOException) {
      false
    }

  private fun drop(entry: Entry) {
    entries.remove(entry.path.toString())
    try {
      SystemFileSystem.delete(entry.path, mustExist = false)
    } catch (_: IOException) {
      return
    }
  }

  private fun <T> locked(block: () -> T): T = guard.withLock(REGISTRY, block)

  private const val REGISTRY = "derived-files"
}
