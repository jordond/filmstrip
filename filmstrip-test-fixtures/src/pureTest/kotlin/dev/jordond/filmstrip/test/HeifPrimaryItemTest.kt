package dev.jordond.filmstrip.test

import dev.jordond.filmstrip.InternalFilmstripApi
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.picture.heif.HeifCodec
import dev.jordond.filmstrip.picture.heif.heifCodedImages
import dev.jordond.filmstrip.picture.heif.heifPrimaryExtent
import dev.jordond.filmstrip.picture.heif.heifPrimaryItem
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import kotlin.test.Test

@OptIn(InternalFilmstripApi::class)
class HeifPrimaryItemTest {
  @Test
  fun theSingleHeicNamesAnItemThatReadsAsHevc() {
    val bytes = ColorPictures.HEIC_NCLX_BT709_FULL.bytes()

    val item = heifPrimaryItem(bytes).shouldNotBeNull()
    val coded = heifCodedImages(bytes, listOf(item)).shouldNotBeNull().single()

    coded.codec shouldBe HeifCodec.Hevc
    coded.item shouldBe item
  }

  @Test
  fun theExtentIsTheIspeOfTheItem() {
    heifPrimaryExtent(ColorPictures.HEIC_NCLX_BT709_FULL.bytes()) shouldBe Size(64, 64)
  }

  @Test
  fun aFileThatIsNoHeifNamesNothing() {
    heifPrimaryItem(byteArrayOf(1, 2, 3)).shouldBeNull()
    heifPrimaryExtent(byteArrayOf(1, 2, 3)).shouldBeNull()
  }
}
