package android.util

import java.util.TreeMap

class SparseBooleanArray(
  @Suppress("UNUSED_PARAMETER") initialCapacity: Int = 10,
) {
  private val entries = TreeMap<Int, Boolean>()

  fun put(
    key: Int,
    value: Boolean,
  ) {
    entries[key] = value
  }

  fun append(
    key: Int,
    value: Boolean,
  ) = put(key, value)

  fun get(key: Int): Boolean = entries[key] ?: false

  fun get(
    key: Int,
    valueIfKeyNotFound: Boolean,
  ): Boolean = entries[key] ?: valueIfKeyNotFound

  fun delete(key: Int) {
    entries.remove(key)
  }

  fun clear() = entries.clear()

  fun size(): Int = entries.size

  fun keyAt(index: Int): Int = entries.keys.elementAt(index)

  fun valueAt(index: Int): Boolean = entries.values.elementAt(index)

  fun indexOfKey(key: Int): Int = entries.keys.indexOf(key)
}
