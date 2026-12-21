package dev.jordond.filmstrip.media

import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlin.test.Test

class BytesSourceTest {
  @Test
  fun `writing into the array handed to a media source changes nothing it holds`() {
    val array = byteArrayOf(1, 2, 3, 4)
    val source = MediaSource.ofBytes(array, FormatHint.Mp4)
    val twin = MediaSource.ofBytes(byteArrayOf(1, 2, 3, 4), FormatHint.Mp4)
    val hash = source.hashCode()

    array[0] = 9

    source.hashCode() shouldBe hash
    source shouldBe twin
    source.shouldBeInstanceOf<MediaSource.Bytes>().toByteArray() shouldBe byteArrayOf(1, 2, 3, 4)
  }

  @Test
  fun `writing into the array a media source hands out changes nothing it holds`() {
    val source = MediaSource.ofBytes(byteArrayOf(1, 2, 3, 4)).shouldBeInstanceOf<MediaSource.Bytes>()
    val hash = source.hashCode()

    source.toByteArray()[0] = 9

    source.hashCode() shouldBe hash
    source shouldBe MediaSource.ofBytes(byteArrayOf(1, 2, 3, 4))
    source.toByteArray() shouldBe byteArrayOf(1, 2, 3, 4)
  }

  @Test
  fun `a media source reports the size of the array it holds`() {
    MediaSource.ofBytes(ByteArray(37)).shouldBeInstanceOf<MediaSource.Bytes>().size shouldBe 37
  }

  @Test
  fun `media sources holding different bytes or hints differ`() {
    MediaSource.ofBytes(byteArrayOf(1, 2)) shouldNotBe MediaSource.ofBytes(byteArrayOf(1, 3))
    MediaSource.ofBytes(byteArrayOf(1, 2), FormatHint.Mp4) shouldNotBe MediaSource.ofBytes(byteArrayOf(1, 2))
  }

  @Test
  fun `writing into the array handed to an image source changes nothing it holds`() {
    val array = byteArrayOf(1, 2, 3, 4)
    val source = ImageSource.ofBytes(array)
    val hash = source.hashCode()

    array[0] = 9

    source.hashCode() shouldBe hash
    source shouldBe ImageSource.ofBytes(byteArrayOf(1, 2, 3, 4))
    source.shouldBeInstanceOf<ImageSource.Bytes>().toByteArray() shouldBe byteArrayOf(1, 2, 3, 4)
  }

  @Test
  fun `writing into the array an image source hands out changes nothing it holds`() {
    val source = ImageSource.ofBytes(byteArrayOf(1, 2, 3, 4)).shouldBeInstanceOf<ImageSource.Bytes>()
    val hash = source.hashCode()

    source.toByteArray()[0] = 9

    source.hashCode() shouldBe hash
    source shouldBe ImageSource.ofBytes(byteArrayOf(1, 2, 3, 4))
    source.toByteArray() shouldBe byteArrayOf(1, 2, 3, 4)
  }

  @Test
  fun `an image source reports the size of the array it holds`() {
    ImageSource.ofBytes(ByteArray(37)).shouldBeInstanceOf<ImageSource.Bytes>().size shouldBe 37
  }

  @Test
  fun `image sources holding different bytes differ`() {
    ImageSource.ofBytes(byteArrayOf(1, 2)) shouldNotBe ImageSource.ofBytes(byteArrayOf(1, 3))
  }
}
