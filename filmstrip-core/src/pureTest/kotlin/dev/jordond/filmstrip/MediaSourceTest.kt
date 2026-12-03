package dev.jordond.filmstrip

import dev.jordond.filmstrip.media.FormatHint
import dev.jordond.filmstrip.media.MediaSource
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import kotlin.test.Test

class MediaSourceTest {
  @Test
  fun bytesHoldingTheSameContentAreStillEqual() {
    val a = MediaSource.ofBytes(byteArrayOf(1, 2, 3), FormatHint.Mp4)
    val b = MediaSource.ofBytes(byteArrayOf(1, 2, 3), FormatHint.Mp4)

    b shouldBe a
    b.hashCode() shouldBe a.hashCode()
  }

  @Test
  fun bytesHoldingDifferentContentAreNotEqual() {
    val a = MediaSource.ofBytes(byteArrayOf(1, 2, 3))
    val b = MediaSource.ofBytes(byteArrayOf(1, 2, 4))

    b shouldNotBe a
  }

  @Test
  fun theHintParticipatesInEquality() {
    val mp4 = MediaSource.ofBytes(byteArrayOf(1, 2, 3), FormatHint.Mp4)
    val mov = MediaSource.ofBytes(byteArrayOf(1, 2, 3), FormatHint.Mov)

    mov shouldNotBe mp4
  }

  @Test
  fun theHashIsComputedOnceAndThenReused() {
    val bytes = byteArrayOf(9, 8, 7)
    val source = MediaSource.ofBytes(bytes, FormatHint.Mov)
    val first = source.hashCode()

    bytes[0] = 100

    source.hashCode() shouldBe first
    MediaSource.ofBytes(bytes, FormatHint.Mov).hashCode() shouldNotBe first
  }

  @Test
  fun bytesAreEqualWhetherOrNotTheHashHasBeenAskedFor() {
    val hashed = MediaSource.ofBytes(byteArrayOf(1, 2, 3), FormatHint.Mp4)
    hashed.hashCode()
    val fresh = MediaSource.ofBytes(byteArrayOf(1, 2, 3), FormatHint.Mp4)

    fresh shouldBe hashed
    hashed shouldBe fresh
  }

  @Test
  fun bytesSurviveBeingUsedAsAMapKey() {
    val key = MediaSource.ofBytes(byteArrayOf(4, 5, 6), FormatHint.M4a)
    val cache = mutableMapOf<MediaSource, String>(key to "probed")

    cache[key] shouldBe "probed"
    cache[MediaSource.ofBytes(byteArrayOf(4, 5, 6), FormatHint.M4a)] shouldBe "probed"
    listOf(key, MediaSource.ofBytes(byteArrayOf(4, 5, 6), FormatHint.M4a)).distinct().size shouldBe 1
  }
}
