package dev.jordond.filmstrip.effects.overlay

import dev.jordond.filmstrip.effects.overlay.EncodedPictures.SIZE
import dev.jordond.filmstrip.effects.overlay.EncodedPictures.TEXEL
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.ImageSource
import dev.jordond.filmstrip.test.AppleDisplayP3
import dev.jordond.filmstrip.test.AppleStillSamples
import dev.jordond.filmstrip.test.AvifPicture
import dev.jordond.filmstrip.test.ColorPictures
import dev.jordond.filmstrip.test.HeicPicture
import io.kotest.assertions.withClue
import io.kotest.matchers.nulls.shouldNotBeNull
import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.usePinned
import platform.Foundation.NSData
import platform.Foundation.create

@OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)
internal fun writtenPixels(bytes: ByteArray): PictureRead<OverlayPixels> {
  val data = bytes.usePinned { NSData.create(bytes = it.addressOf(0), length = bytes.size.toULong()) }
  return data.overlayCodes().map { OverlayPixels(it) }
}

internal fun writtenSamples(bytes: ByteArray): ShortArray? =
  (writtenPixels(bytes) as? PictureRead.Read)?.value?.centreSamples()

internal class OrderedRead(
  val name: String,
  val samples: () -> ShortArray?,
) {
  override fun toString(): String = name
}

internal fun orderedReads(written: List<String>): List<OrderedRead> =
  EncodedPictures.STILLS.map { still ->
    OrderedRead(still.name) {
      ImageSource
        .ofBytes(still.bytes)
        .read()
        .orFail(still.name)
        .centreSamples()
    }
  } +
    EncodedPictures.WRITTEN_HEICS.map { heic -> OrderedRead("$heic as written") { writtenSamples(heic.bytes()) } } +
    written.map(::imageIoRead)

private fun imageIoRead(type: String): OrderedRead {
  val name = "$type written by ImageIO"
  val bytes = withClue("ImageIO wrote no $type") { AppleDisplayP3.picture(type, SIZE, TEXEL).shouldNotBeNull() }
  return OrderedRead(name) {
    ImageSource
      .ofBytes(bytes)
      .read()
      .orFail(name)
      .centreSamples()
  }
}

internal fun orderMisses(reads: List<OrderedRead>): List<String> {
  val answers = reads.associateWith { mutableSetOf<List<Int>>() }
  val misses = mutableListOf<String>()
  repeat(ORDER_ROUNDS) { round ->
    (if (round % 2 == 0) reads else reads.asReversed()).forEach { next ->
      val read = next.samples()
      if (read == null) {
        misses += "$next read no samples"
      } else {
        answers.getValue(next) += read.map { it.toInt() and SAMPLE_MASK }
      }
    }
  }
  answers.filterValues { it.size > 1 }.forEach { (picture, seen) ->
    misses += "$picture read ${seen.size} ways, $seen"
  }
  return misses
}

private const val ORDER_ROUNDS = 24

internal class Still(
  val name: String,
  val bytes: ByteArray,
  val decodes: (ShortArray?) -> List<ShortArray>,
)

internal object EncodedPictures {
  val SIZE = Size(16, 8)
  const val TEXEL = 0xFFC08040.toInt()

  val STILLS by lazy {
    ColorPictures.RASTER_REPRESENTATIVES.map { still ->
      val name = if (still is AvifPicture) "AVIF $still" else "$still"
      Still(name, still.bytes()) { AppleStillSamples.of(still, it) }
    } +
      ColorPictures.HEIC_NCLX_BT709_FULL.let { heic ->
        Still("$heic grid", heic.gridBytes()) { AppleStillSamples.of(heic, it) }
      }
  }

  val WRITTEN_HEICS by lazy { ColorPictures.RASTER_REPRESENTATIVES.filterIsInstance<HeicPicture>() }

  const val TOLERANCE = AppleStillSamples.TOLERANCE

  fun Short.toCode(): Float = (toInt() and SAMPLE_MASK) / EIGHT_BIT_STEP.toFloat()
}
