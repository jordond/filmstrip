package android.util

import java.util.TreeMap

class SparseArray<E>(
  @Suppress("UNUSED_PARAMETER") initialCapacity: Int = 10,
) {
  private val entries = TreeMap<Int, E>()

  fun put(
    key: Int,
    value: E,
  ) {
    entries[key] = value
  }

  fun append(
    key: Int,
    value: E,
  ) = put(key, value)

  fun get(key: Int): E? = entries[key]

  fun get(
    key: Int,
    valueIfKeyNotFound: E,
  ): E = entries[key] ?: valueIfKeyNotFound

  fun delete(key: Int) {
    entries.remove(key)
  }

  fun remove(key: Int) = delete(key)

  fun clear() = entries.clear()

  fun size(): Int = entries.size

  fun keyAt(index: Int): Int = entries.keys.elementAt(index)

  fun valueAt(index: Int): E = entries.values.elementAt(index)

  fun indexOfKey(key: Int): Int = entries.keys.indexOf(key)
}
