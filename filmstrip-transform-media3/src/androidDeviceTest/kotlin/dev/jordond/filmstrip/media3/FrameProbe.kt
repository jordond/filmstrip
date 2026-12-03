package dev.jordond.filmstrip.media3

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import dev.jordond.filmstrip.color.ArgbColor
import dev.jordond.filmstrip.color.authoredHdrNits
import dev.jordond.filmstrip.color.signalFromNits
import dev.jordond.filmstrip.media.HdrTransfer
import dev.jordond.filmstrip.test.writeAtomically
import java.io.File
import kotlin.math.abs
import kotlin.math.roundToInt

internal class Region(
  val left: Float,
  val top: Float,
  val right: Float,
  val bottom: Float,
)

internal fun badgeFile(context: Context): File {
  val file = File(context.cacheDir, "badge.png")
  if (file.exists()) return file
  val bitmap = Bitmap.createBitmap(BADGE_PX, BADGE_PX, Bitmap.Config.ARGB_8888)
  bitmap.eraseColor(BADGE_COLOR.argb)
  file.writeAtomically { bitmap.compress(Bitmap.CompressFormat.PNG, PNG_QUALITY, it) }
  return file
}

internal fun Bitmap.gainedOver(
  plain: Bitmap,
  region: Region,
): Float = badgeFraction(region) - plain.badgeFraction(region)

internal fun Bitmap.gainedOver(
  plain: Bitmap,
  region: Region,
  transfer: HdrTransfer,
): Float = hdrBadgeFraction(region, transfer) - plain.hdrBadgeFraction(region, transfer)

internal fun hdrBadgeSignal(transfer: HdrTransfer): List<Int> =
  transfer.signalFromNits(authoredHdrNits(BADGE_COLOR)).map { (it * MAX_CHANNEL).roundToInt() }

private fun Bitmap.hdrBadgeFraction(
  region: Region,
  transfer: HdrTransfer,
): Float {
  val badge = hdrBadgeSignal(transfer)
  var hits = 0
  for (row in 0 until CELLS) {
    for (column in 0 until CELLS) {
      val x = region.left + (region.right - region.left) * (column + 0.5f) / CELLS
      val y = region.top + (region.bottom - region.top) * (row + 0.5f) / CELLS
      val read = averageAt(x, y).toList()
      if (read.indices.all { abs(read[it] - badge[it]) <= HDR_BADGE_CODES }) hits++
    }
  }
  return hits.toFloat() / (CELLS * CELLS)
}

internal fun Bitmap.badgeFraction(region: Region): Float {
  var hits = 0
  for (row in 0 until CELLS) {
    for (column in 0 until CELLS) {
      val x = region.left + (region.right - region.left) * (column + 0.5f) / CELLS
      val y = region.top + (region.bottom - region.top) * (row + 0.5f) / CELLS
      if (isBadgeAt(x, y)) hits++
    }
  }
  return hits.toFloat() / (CELLS * CELLS)
}

internal fun Bitmap.badgeSpan(fy: Float): Float {
  var hits = 0
  for (column in 0 until SPAN_SAMPLES) {
    if (isBadgeAt((column + 0.5f) / SPAN_SAMPLES, fy)) hits++
  }
  return hits.toFloat() / SPAN_SAMPLES
}

internal fun Bitmap.badgeCentre(fy: Float): Float? {
  var sum = 0f
  var hits = 0
  for (column in 0 until CENTRE_SAMPLES) {
    val fx = (column + 0.5f) / CENTRE_SAMPLES
    if (isBadgeAt(fx, fy)) {
      sum += fx
      hits++
    }
  }
  return if (hits == 0) null else sum / hits
}

internal fun Bitmap.blendedOver(
  plain: Bitmap,
  opaque: Bitmap,
  region: Region,
): Float {
  var numerator = 0.0
  var denominator = 0.0

  fun accumulate(
    here: Int,
    under: Int,
    full: Int,
  ) {
    val reach = (full - under).toDouble()
    numerator += (here - under) * reach
    denominator += reach * reach
  }

  for (row in 0 until CELLS) {
    for (column in 0 until CELLS) {
      val x = region.left + (region.right - region.left) * (column + 0.5f) / CELLS
      val y = region.top + (region.bottom - region.top) * (row + 0.5f) / CELLS
      val here = averageAt(x, y)
      val under = plain.averageAt(x, y)
      val full = opaque.averageAt(x, y)
      accumulate(here.first, under.first, full.first)
      accumulate(here.second, under.second, full.second)
      accumulate(here.third, under.third, full.third)
    }
  }

  require(
    denominator > BLEND_FLOOR,
  ) { "an opaque badge barely moves this region, so no alpha can be read: $denominator" }
  return (numerator / denominator).toFloat()
}

internal fun Bitmap.isBadgeAt(
  fx: Float,
  fy: Float,
): Boolean {
  val (red, green, blue) = averageAt(fx, fy)
  return red - green in CHANNEL_GAP && green - blue in CHANNEL_GAP && red - blue > CHANNEL_SPAN
}

internal fun Bitmap.averageAt(
  fx: Float,
  fy: Float,
): Triple<Int, Int, Int> {
  val left = ((width - PATCH) * fx).toInt().coerceIn(0, width - PATCH)
  val top = ((height - PATCH) * fy).toInt().coerceIn(0, height - PATCH)
  var red = 0
  var green = 0
  var blue = 0
  for (x in left until left + PATCH) {
    for (y in top until top + PATCH) {
      val pixel = getPixel(x, y)
      red += Color.red(pixel)
      green += Color.green(pixel)
      blue += Color.blue(pixel)
    }
  }
  val sampled = PATCH * PATCH
  return Triple(red / sampled, green / sampled, blue / sampled)
}

internal fun distance(
  a: Triple<Int, Int, Int>,
  b: Triple<Int, Int, Int>,
): Int = abs(a.first - b.first) + abs(a.second - b.second) + abs(a.third - b.third)

internal fun luminance(color: Triple<Int, Int, Int>): Int = color.first + color.second + color.third

internal val BADGE_COLOR = ArgbColor(0xFFFF8C00)
internal const val BADGE_PX = 64
internal const val BADGE_SCALE = 0.3f

internal const val COVERED = 0.6f

internal const val HDR_BADGE_CODES = 8
private const val MAX_CHANNEL = 255
internal const val UNTOUCHED = 0.1f

internal val CHANNEL_GAP = 40..190
internal const val CHANNEL_SPAN = 140

internal const val CELLS = 6
internal const val PATCH = 4
internal const val SPAN_SAMPLES = 40

internal const val CENTRE_SAMPLES = 80

internal const val BLEND_FLOOR = 50_000.0
internal const val PNG_QUALITY = 100
