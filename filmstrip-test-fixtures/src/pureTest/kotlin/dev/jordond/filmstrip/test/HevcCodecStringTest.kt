package dev.jordond.filmstrip.test

import dev.jordond.filmstrip.InternalFilmstripApi
import dev.jordond.filmstrip.picture.heif.heifCodedImages
import dev.jordond.filmstrip.picture.heif.hevcCodecString
import io.kotest.assertions.withClue
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import kotlin.test.Test

@OptIn(InternalFilmstripApi::class)
class HevcCodecStringTest {
  @Test
  fun theRecordTheSpikeMeasuredNamesHvc1Dot4Dot10() {
    val record =
      byteArrayOf(1, 0x04, 0x08, 0, 0, 0, 0x9D.toByte(), 0xB8.toByte(), 0, 0, 0, 0, 30, 0, 0, 0)

    hevcCodecString(record) shouldBe "hvc1.4.10.L30.9D.B8"
  }

  @Test
  fun theFieldsOfTheRecordBuildTheString() {
    for (profile in listOf(1, 2, 4)) {
      for (tierHigh in listOf(false, true)) {
        val first = (if (tierHigh) 0x20 else 0) or profile
        val compatibility = 1 shl (31 - profile)
        val record =
          byteArrayOf(
            1,
            first.toByte(),
            (compatibility ushr 24).toByte(),
            (compatibility ushr 16).toByte(),
            (compatibility ushr 8).toByte(),
            compatibility.toByte(),
            0x90.toByte(),
            0,
            0,
            0,
            0,
            0,
            120,
          )
        val reversed = 1 shl profile

        hevcCodecString(record) shouldBe
          "hvc1.$profile.${reversed.toString(16).uppercase()}.${if (tierHigh) "H" else "L"}120.90"
      }
    }
  }

  @Test
  fun aProfileSpaceTakesALetter() {
    val record = byteArrayOf(1, 0x44, 0x08, 0, 0, 0, 0, 0, 0, 0, 0, 0, 93)

    hevcCodecString(record) shouldBe "hvc1.A4.10.L93"
  }

  @Test
  fun theRecordOfEveryFixtureNamesItsOwnFields() {
    for (still in HeicSubsampledPictures.ALL) {
      val bytes = still.bytes(CicpTag(1, 13, 6, false))
      val record =
        (1L..MAX_ITEM)
          .firstNotNullOfOrNull { heifCodedImages(bytes, listOf(it))?.singleOrNull() }
          .shouldNotBeNull()
          .configuration
      val first = record[1].toInt() and 0xFF
      val compatibility =
        record.slice(2..5).joinToString("") { (it.toInt() and 0xFF).toString(2).padStart(8, '0') }.reversed()
      val constraints =
        record.slice(6..11).map { (it.toInt() and 0xFF).toString(16).uppercase() }.dropLastWhile { it == "0" }

      val expected =
        listOf(
          "hvc1.${first and 0x1F}",
          compatibility.toLong(2).toString(16).uppercase(),
          "${if (first and 0x20 != 0) "H" else "L"}${record[12].toInt() and 0xFF}",
        ) + constraints

      withClue(still.name) { hevcCodecString(record) shouldBe expected.joinToString(".") }
    }
  }

  @Test
  fun aShortRecordGivesNull() {
    hevcCodecString(ByteArray(12)).shouldBeNull()
  }

  private companion object {
    const val MAX_ITEM = 8L
  }
}
