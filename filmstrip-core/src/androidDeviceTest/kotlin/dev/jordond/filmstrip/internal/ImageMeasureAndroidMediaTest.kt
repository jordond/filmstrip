package dev.jordond.filmstrip.internal

import android.graphics.BitmapFactory
import android.graphics.Color
import android.net.Uri
import android.os.Build
import androidx.test.platform.app.InstrumentationRegistry
import dev.jordond.filmstrip.FilmstripContext
import dev.jordond.filmstrip.media.EXIF_ORIENTATION_NORMAL
import dev.jordond.filmstrip.media.ImageSource
import dev.jordond.filmstrip.media.probe.IMAGE_PROBE_SIZE
import dev.jordond.filmstrip.media.probe.MIRRORED_IMAGE_PROBE_ORIENTATION
import dev.jordond.filmstrip.media.probe.rotatedImageProbeBytes
import io.kotest.assertions.withClue
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.test.runTest
import org.junit.Assume.assumeTrue
import java.io.File
import kotlin.test.Test

class ImageMeasureAndroidMediaTest {
  private val context = InstrumentationRegistry.getInstrumentation().targetContext

  init {
    FilmstripContext.install(context)
  }

  @Test
  fun aJpegInMemoryMeasuresToItsBoundsUnderTheNameTheDecoderGivesIt() =
    runTest {
      val measured =
        measureImage(
          ImageSource.ofBytes(rotatedImageProbeBytes(EXIF_ORIENTATION_NORMAL)),
        ).shouldBeInstanceOf<ImageMeasurement.Measured>()

      measured.size shouldBe IMAGE_PROBE_SIZE
      measured.exifOrientation shouldBe EXIF_ORIENTATION_NORMAL
      measured.format shouldBe "jpeg"
    }

  @Test
  fun aMirroredJpegOnDiskReportsItsStoredBoundsAndItsTag() =
    runTest {
      val file = File(context.cacheDir, "measure-mirrored.jpg")
      file.writeBytes(rotatedImageProbeBytes(MIRRORED_IMAGE_PROBE_ORIENTATION, bigEndian = false))

      val measured = measureImage(ImageSource.ofPath(file.path)).shouldBeInstanceOf<ImageMeasurement.Measured>()

      measured.size shouldBe IMAGE_PROBE_SIZE
      measured.exifOrientation shouldBe MIRRORED_IMAGE_PROBE_ORIENTATION
      file.delete()
    }

  @Test
  fun aHeicFromHeifEncQ95OfAHalfAlphaPngReadsTheAlphaItsDecoderKeeps() =
    runTest {
      assumeTrue(Build.VERSION.SDK_INT >= HEIC_MIN_API)

      val bytes = HEIC_HALF.hex()

      heifDecoderKeepsAlpha shouldBe decodedKeepsAlpha(bytes)
      readsAlphaEveryWay(bytes, "heic", expected = heifDecoderKeepsAlpha)
    }

  @Test
  fun anAvifFromAvifEncQ100Yuv444Bt709OfAHalfAlphaPngReadsTheAlphaItsDecoderKeeps() =
    runTest {
      assumeTrue(Build.VERSION.SDK_INT >= AVIF_MIN_API)

      val bytes = AVIF_HALF.hex()

      avifDecoderKeepsAlpha shouldBe decodedKeepsAlpha(bytes)
      readsAlphaEveryWay(bytes, "avif", expected = avifDecoderKeepsAlpha)
    }

  private fun decodedKeepsAlpha(bytes: ByteArray): Boolean {
    val decoded =
      BitmapFactory.decodeByteArray(
        bytes,
        0,
        bytes.size,
        BitmapFactory.Options().apply {
          inPremultiplied =
            false
        },
      )
    val pixels =
      IntArray(decoded.width * decoded.height).also {
        decoded.getPixels(it, 0, decoded.width, 0, 0, decoded.width, decoded.height)
      }
    return pixels.any { Color.alpha(it) < OPAQUE }
  }

  private suspend fun readsAlphaEveryWay(
    bytes: ByteArray,
    extension: String,
    expected: Boolean = true,
  ) {
    val file = File(context.cacheDir, "measure-alpha.$extension")
    file.writeBytes(bytes)
    val sources =
      listOf(
        ImageSource.ofBytes(bytes),
        ImageSource.ofPath(file.path),
        ImageSource.ofUri(Uri.fromFile(file).toString()),
      )

    for (source in sources) {
      withClue("$source") {
        measureImage(source).shouldBeInstanceOf<ImageMeasurement.Measured>().hasAlpha shouldBe expected
      }
    }
    file.delete()
  }

  @Test
  fun aMissingFileOrADirectoryIsUnreadable() =
    runTest {
      measureImage(
        ImageSource.ofPath(File(context.cacheDir, "measure-absent.jpg").path),
      ).shouldBeInstanceOf<ImageMeasurement.Unreadable>()
      measureImage(ImageSource.ofPath(context.cacheDir.path)).shouldBeInstanceOf<ImageMeasurement.Unreadable>()
    }

  @Test
  fun aContentUriNoProviderServesIsUnreadableInTheResolversWords() =
    runTest {
      val unread = measureImage(ImageSource.ofUri(ABSENT_PROVIDER)).shouldBeInstanceOf<ImageMeasurement.Unreadable>()

      withClue("the resolver's reason was lost: ${unread.reason}") {
        unread.reason.contains("No content provider").shouldBeTrue()
      }
    }

  @Test
  fun bytesTheDecoderDoesNotRecogniseAreUnreadable() =
    runTest {
      measureImage(ImageSource.ofBytes(ByteArray(64) { it.toByte() })).shouldBeInstanceOf<ImageMeasurement.Unreadable>()
    }
}

private const val ABSENT_PROVIDER = "content://dev.jordond.filmstrip.absent/still.jpg"

private const val HEIC_MIN_API = 28

private const val OPAQUE = 255
private const val AVIF_MIN_API = 34

private fun String.hex(): ByteArray = chunked(2).map { it.toInt(16).toByte() }.toByteArray()

private const val HEIC_HALF =
  "0000001c6674797068656963000000006d696631686569636d696166000002456d657461000000000000002168646c720000" +
    "000000000000706963740000000000000000000000000000000034696c6f6300000000444000020001000000000269000100" +
    "0000000000001e0002000000000287000100000000000000170000003869696e6600000000000200000015696e6665020000" +
    "0000010000687663310000000015696e6665020000000002000068766331000000000e7069746d0000000000010000018469" +
    "7072700000015e6970636f00000078687663430103700000009000000000001ef000fcfdf8f800000f03600001001840010c" +
    "01ffff03700000030090000003000003001eba0240610001002b42010103700000030090000003000003001ea020810596ea" +
    "4929ae6e021a0c0800000300c800000300084062000100074401c172b0224000000013636f6c726e636c780001000d000680" +
    "0000001469737065000000000000004000000040000000107069786900000000030808080000007268766343010408000000" +
    "9ff8000000001ef000fcfcf8f800000f03600001001740010c01ffff0408000003009ff800000300001eba02406100010026" +
    "4201010408000003009ff800000300001ec08204165ba924a6b9b0200000030320000003002162000100074401c172b02240" +
    "0000000e7069786900000000010800000027617578430000000075726e3a6d7065673a686576633a323031353a6175786964" +
    "3a31000000001e69706d61000000000000000200010481020304000204850306870000001a69726566000000000000000e61" +
    "75786c0002000100010000003d6d6461740000001a2801af06b863b0dcffcdcdfffff928efa1fe86809ff888da0ff0000000" +
    "132801ae0d707c8f7aaaff95fb078e989fb9bb6c"

private const val AVIF_HALF =
  "00000020667479706176696600000000617669666d6966316d6961664d413141000001866d65746100000000000000216864" +
    "6c72000000000000000070696374000000000000000000000000000000000e7069746d0000000000010000002c696c6f6300" +
    "00000044000002000100000001000001c500000026000200000001000001ae000000170000004269696e6600000000000200" +
    "00001a696e6665020000000001000061763031436f6c6f72000000001a696e6665020000000002000061763031416c706861" +
    "000000001a69726566000000000000000e6175786c000200010001000000c3697072700000009d6970636f00000014697370" +
    "65000000000000004000000040000000107069786900000000030808080000000c617631438120000000000013636f6c726e" +
    "636c780001000d0001800000000e706978690000000001080000000c6176314381001c000000003861757843000000007572" +
    "6e3a6d7065673a6d706567423a636963703a73797374656d733a617578696c696172793a616c706861000000001e69706d61" +
    "00000000000000020001040102830400020401058607000000456d64617412000a0618157ffd8540320b1000bd30774c7f8a" +
    "193a5c12000a0938157ffd84043406403217100000b451b4f170290464083b7b5f489c784a21820654"
