package android.util

import java.util.TreeMap

class LongSparseArray<E>(
  @Suppress("UNUSED_PARAMETER") initialCapacity: Int = 10,
) {
  private val entries = TreeMap<Long, E>()

  fun put(
    key: Long,
    value: E,
  ) {
    entries[key] = value
  }

  fun append(
    key: Long,
    value: E,
  ) = put(key, value)

  fun get(key: Long): E? = entries[key]

  fun get(
    key: Long,
    valueIfKeyNotFound: E,
  ): E = entries[key] ?: valueIfKeyNotFound

  fun delete(key: Long) {
    entries.remove(key)
  }

  fun remove(key: Long) = delete(key)

  fun clear() = entries.clear()

  fun size(): Int = entries.size

  fun keyAt(index: Int): Long = entries.keys.elementAt(index)

  fun valueAt(index: Int): E = entries.values.elementAt(index)

  fun indexOfKey(key: Long): Int = entries.keys.indexOf(key)
}
