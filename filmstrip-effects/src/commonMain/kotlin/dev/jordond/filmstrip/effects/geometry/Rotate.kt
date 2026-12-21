package dev.jordond.filmstrip.effects.geometry

import androidx.compose.runtime.Immutable
import dev.drewhamilton.poko.Poko
import dev.jordond.filmstrip.InternalFilmstripApi
import dev.jordond.filmstrip.edit.EffectsBuilder
import dev.jordond.filmstrip.effect.EffectId
import dev.jordond.filmstrip.effect.EffectIds
import dev.jordond.filmstrip.effect.EffectSpec
import dev.jordond.filmstrip.effect.EffectStage
import dev.jordond.filmstrip.geometry.Size
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Rotate the frame, counter-clockwise.
 *
 * The rotation is baked into the pixels rather than written as container metadata. Source
 * orientation is corrected automatically, so this is deliberate rotation on top of that.
 *
 * @property degrees Degrees counter-clockwise. A multiple of 90 turns the frame exactly. Any other angle turns the
 * picture about its centre and grows the frame to the bounding box [turnedFrame] answers, with black in the corners
 * the picture leaves.
 */
@Immutable
@Poko
public class Rotate(
  public val degrees: Int,
) : EffectSpec {
  override val id: EffectId get() = EffectIds.ROTATE

  override val stage: EffectStage get() = EffectStage.Geometry
}

/**
 * Rotate counter-clockwise by [degrees], baked into the pixels.
 */
public fun EffectsBuilder.rotate(degrees: Int): EffectsBuilder = add(Rotate(degrees))

/**
 * The frame this rotation leaves out of a frame of [size].
 *
 * A quarter turn swaps the two sides and a half turn keeps them. Any other angle grows the frame to the bounding box
 * of the turned picture, each side rounded to the nearest pixel and then down to an even one, so a 1920x1080 frame
 * turned 30 degrees lands on 2202x1894. Every backend draws onto this frame and the planner sizes the output from it,
 * so they agree on the frame a rotation hands on.
 */
@InternalFilmstripApi
public fun Rotate.turnedFrame(size: Size): Size {
  if (degrees % HALF_TURN_DEGREES == 0) return size
  if (degrees % QUARTER_TURN_DEGREES == 0) return Size(size.height, size.width)
  val radians = degrees * PI / HALF_TURN_DEGREES
  val cos = abs(cos(radians))
  val sin = abs(sin(radians))
  return Size(
    evenSide(size.width * cos + size.height * sin),
    evenSide(size.width * sin + size.height * cos),
  )
}

/**
 * The aspect this rotation leaves out of a frame whose exact width over height is [aspect].
 *
 * A quarter turn turns the aspect over and a half turn keeps it. Any other angle takes the bounding box of the turned
 * picture from the exact aspect, so the pixel rounding [turnedFrame] does is not carried into it.
 */
@InternalFilmstripApi
public fun Rotate.turnedAspect(aspect: Float): Float {
  if (degrees % HALF_TURN_DEGREES == 0) return aspect
  if (degrees % QUARTER_TURN_DEGREES == 0) return 1f / aspect
  val radians = degrees * PI / HALF_TURN_DEGREES
  val cos = abs(cos(radians))
  val sin = abs(sin(radians))
  return ((aspect * cos + sin) / (aspect * sin + cos)).toFloat()
}

/**
 * Where each pixel of the turned frame reads from in a frame of [inputSize].
 *
 * The answer is a column-major 3x3 affine matrix from the uv of the turned frame, which is [turnedFrame] of
 * [inputSize], to the uv of the input frame. Both uv spaces have the origin at the bottom left with y up, and the
 * turn is about both centres with no scale, counter-clockwise. A turned pixel whose centre maps outside the unit
 * square is a corner the picture leaves. A quarter turn answers its exact constants, and [degrees] of any sign or
 * size reduce modulo a full turn.
 */
@InternalFilmstripApi
public fun Rotate.frameToSource(inputSize: Size): FloatArray {
  val reduced = degrees.mod(FULL_TURN_DEGREES)
  if (reduced % QUARTER_TURN_DEGREES == 0) return QUARTER_MATRICES[reduced / QUARTER_TURN_DEGREES].copyOf()
  val turned = turnedFrame(inputSize)
  val radians = reduced * PI / HALF_TURN_DEGREES
  val cos = cos(radians)
  val sin = sin(radians)
  val width = inputSize.width.toDouble()
  val height = inputSize.height.toDouble()
  val a00 = cos * turned.width / width
  val a01 = sin * turned.height / width
  val a10 = -sin * turned.width / height
  val a11 = cos * turned.height / height
  return floatArrayOf(
    a00.toFloat(),
    a10.toFloat(),
    0f,
    a01.toFloat(),
    a11.toFloat(),
    0f,
    (CENTRE - CENTRE * (a00 + a01)).toFloat(),
    (CENTRE - CENTRE * (a10 + a11)).toFloat(),
    1f,
  )
}

private fun evenSide(side: Double): Int {
  val rounded = side.roundToInt()
  return (rounded - rounded % EVEN).coerceAtLeast(EVEN)
}

private const val HALF_TURN_DEGREES = 180
private const val QUARTER_TURN_DEGREES = 90
private const val EVEN = 2
private const val FULL_TURN_DEGREES = 360
private const val CENTRE = 0.5

private val QUARTER_MATRICES =
  listOf(
    floatArrayOf(1f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 1f),
    floatArrayOf(0f, -1f, 0f, 1f, 0f, 0f, 0f, 1f, 1f),
    floatArrayOf(-1f, 0f, 0f, 0f, -1f, 0f, 1f, 1f, 1f),
    floatArrayOf(0f, 1f, 0f, -1f, 0f, 0f, 1f, 0f, 1f),
  )
