package dev.jordond.filmstrip.media3.internal

internal class LatestTimes {
  private var count = 0
  private var latest = 0L
  private var before = 0L

  fun add(time: Long) {
    when {
      count == 0 -> {
        latest = time
      }
      time >= latest -> {
        before = latest
        latest = time
      }
      count == 1 || time > before -> {
        before = time
      }
    }
    if (count < 2) count++
  }

  fun toList(): List<Long> = listOf(latest, before).take(count)
}
