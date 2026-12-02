package dev.jordond.filmstrip.effects.overlay

import dev.jordond.filmstrip.effect.EffectResolution
import dev.jordond.filmstrip.effects.BuiltInEffectResolver
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.toByteArray
import dev.jordond.filmstrip.style.TextStyle
import dev.jordond.filmstrip.test.sampleOfCode
import io.kotest.assertions.withClue
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlin.js.ExperimentalWasmJsInterop
import kotlin.test.Test
import kotlin.test.assertFailsWith

@OptIn(ExperimentalWasmJsInterop::class)
class WebTextCoverageTest {
  @Test
  fun textAtFullAlphaKeepsTheCoverageItsOwnColorDrawsAt() {
    for (ink in INKS) {
      val coverage = drawnCoverage(ink, TEXT_TILE_SIDE)
      val samples = platedSamples(coverage, ink, plate = null)
      val canvas = plainCanvasRead(ink)

      val missed = (canvas.indices step CHANNELS).count { sampleAt(samples, it) != alphaOf(canvas, it) }
      withClue("${ink.hex()} text kept a coverage apart from its own color's at $missed texels") { missed shouldBe 0 }
      withClue("${ink.hex()} text drew nothing") { canvas.indices.any { canvas[it] != 0.toByte() } shouldBe true }
    }
  }

  @Test
  fun everyTileIsFilledInTheTextColorAtFullAlpha() {
    for (ink in INKS + TRANSLUCENT_INK) {
      val fills = mutableSetOf<String>()

      textCoverage(WIDE, TALL, ink, NO_SIDE_LIMIT, tileSide = TINY_TILE_SIDE) { context, _ ->
        fills += context.fillStyle
      }

      withClue("${ink.hex()} text was filled in $fills") { fills shouldBe setOf(cssHexOf(ink)) }
    }
  }

  @Test
  fun aBrowserCoversGlyphsByTheColorTheyAreDrawnIn() {
    val white = alphasOf(plainCanvasRead(WHITE))

    for (ink in INKS) {
      withClue("${ink.hex()} glyphs cover as white ones do") { alphasOf(plainCanvasRead(ink)) shouldNotBe white }
    }
  }

  @Test
  fun textDrawnInTilesMatchesItDrawnOnOneCanvas() {
    for (ink in INKS) {
      val whole = drawnCoverage(ink, TEXT_TILE_SIDE)
      val tiled = drawnCoverage(ink, TINY_TILE_SIDE)

      withClue("${ink.hex()} text drawn in $TINY_TILE_SIDE pixel tiles") { tiled shouldBe whole }
    }
  }

  @Test
  fun aColumnTallerThanTwoTilesIsCoveredOnEveryRow() {
    val drawn =
      textCoverage(1, TALL_COLUMN.toLong(), WHITE, NO_SIDE_LIMIT) { context, _ ->
        context.fillRect(0.0, 0.0, 1.0, TALL_COLUMN.toDouble())
      }

    val coverage = drawn.shouldBeInstanceOf<TextRaster.Drawn<ByteArray>>().pixels
    (TALL_COLUMN > 2 * TEXT_TILE_SIDE) shouldBe true
    coverage.size shouldBe TALL_COLUMN * CHANNELS
    val bare = (0 until TALL_COLUMN).filter { (coverage[it * CHANNELS + ALPHA].toInt() and BYTE) != BYTE }
    withClue("rows ${bare.take(SHOWN)} of $TALL_COLUMN are not covered") { bare.isEmpty() shouldBe true }
  }

  @Test
  fun textTallerThanATileDrawsInEveryTile() {
    val raster = drawnText(LONG_TEXT, LONG_STYLE, FRAME, NO_SIDE_LIMIT)
    val (width, height) = raster.size.width to raster.size.height

    withClue("the long text stands $height tall") { (height > 2 * TEXT_TILE_SIDE) shouldBe true }
    for (top in 0 until height step TEXT_TILE_SIDE) {
      val rows = top until minOf(top + TEXT_TILE_SIDE, height)
      val covered = rows.any { y -> (0 until width).any { sampleAt(raster.samples, (y * width + it) * CHANNELS) > 0 } }
      withClue("the tile from row $top holds no text") { covered shouldBe true }
    }
  }

  @Test
  fun textTallerThanATileResolvesUnderTheTextureSideAndNotPastIt() {
    val maxSide = 2 * TEXT_TILE_SIDE
    val capabilities = textCapabilities(maxSide)
    val line = drawnText("i", LONG_STYLE, FRAME).size.height
    val text = List((TEXT_TILE_SIDE + maxSide) / 2 / line) { "i" }.joinToString("\n")
    val height = drawnText(text, LONG_STYLE, FRAME, maxSide).size.height
    withClue("the text stands $height tall") { (height in TEXT_TILE_SIDE + 1..maxSide) shouldBe true }

    val resolver = BuiltInEffectResolver()
    val fits = resolver.resolve(TextOverlay(text, LONG_STYLE), capabilities, TEXT_ATTRIBUTES)
    withClue("the text $height tall resolved as $fits") { fits.shouldBeInstanceOf<EffectResolution.Resolved>() }

    val past = resolver.resolve(TextOverlay(LONG_TEXT, LONG_STYLE), capabilities, TEXT_ATTRIBUTES)
    val refused = rasterizeText(LONG_TEXT, LONG_STYLE, FRAME, maxSide).shouldBeInstanceOf<TextRaster.Refused>()
    val unsupported =
      withClue("the long text resolved as $past") {
        past.shouldBeInstanceOf<EffectResolution.Unsupported>()
      }
    unsupported.message shouldBe refused.reason
  }

  @Test
  fun aRasterATileWideDrawsInOneTileAndOneTexelMoreInFour() {
    val side = TEXT_TILE_SIDE
    val one = filledInTiles(side)
    withClue("a $side pixel square drew in ${one.tiles} tiles") { one.tiles shouldBe 1 }
    for ((x, y) in listOf(0 to 0, side / 2 to side / 2, side - 1 to side - 1)) {
      withClue("texel $x, $y of the $side pixel square") { alphaAt(one.coverage, side, x, y) shouldBe BYTE }
    }

    val four = filledInTiles(side + 1)
    withClue("a ${side + 1} pixel square drew in ${four.tiles} tiles") { four.tiles shouldBe 4 }
    val seams = listOf(0, side - 1, side)
    val bare =
      (0..side)
        .flatMap { along -> seams.flatMap { across -> listOf(along to across, across to along) } }
        .filter { (x, y) -> alphaAt(four.coverage, side + 1, x, y) != BYTE }
    withClue("texels ${bare.take(SHOWN)} on the corners and seams are not covered") { bare.isEmpty() shouldBe true }
  }

  @Test
  fun everyTileCanvasIsSetToNothingOnceItIsRead() {
    val contexts = mutableListOf<OverlayContext2D>()

    textCoverage(WIDE, TALL, WHITE, NO_SIDE_LIMIT, tileSide = TINY_TILE_SIDE) { context, _ ->
      contexts += context
    }

    withClue("the text drew ${contexts.size} tiles") { (contexts.size > 1) shouldBe true }
    val held = contexts.filter { it.canvas.width != 0 || it.canvas.height != 0 }
    withClue("${held.size} of ${contexts.size} tile canvases still hold pixels") { held.isEmpty() shouldBe true }
  }

  @Test
  fun aTileCanvasIsSetToNothingWhenDrawingItThrows() {
    var drawnOn: OverlayContext2D? = null

    assertFailsWith<IllegalStateException> {
      textCoverage(WIDE, TALL, WHITE, NO_SIDE_LIMIT) { context, _ ->
        drawnOn = context
        error("the draw failed")
      }
    }

    val canvas = withClue("the draw was never called") { drawnOn.shouldNotBeNull() }.canvas
    withClue("the tile canvas still holds pixels") { (canvas.width to canvas.height) shouldBe (0 to 0) }
  }

  private class Filled(
    val coverage: ByteArray,
    val tiles: Int,
  )

  private fun filledInTiles(side: Int): Filled {
    var tiles = 0
    val drawn =
      textCoverage(side.toLong(), side.toLong(), WHITE, NO_SIDE_LIMIT) { context, _ ->
        tiles++
        context.fillRect(0.0, 0.0, side.toDouble(), side.toDouble())
      }
    return Filled(drawn.shouldBeInstanceOf<TextRaster.Drawn<ByteArray>>().pixels, tiles)
  }

  private fun alphaAt(
    coverage: ByteArray,
    width: Int,
    x: Int,
    y: Int,
  ): Int = coverage[(y * width + x) * CHANNELS + ALPHA].toInt() and BYTE

  private fun drawnCoverage(
    ink: Int,
    tileSide: Int,
  ): ByteArray {
    val drawn =
      textCoverage(WIDE, TALL, ink, NO_SIDE_LIMIT, tileSide = tileSide) { context, _ ->
        drawLines(context)
      }
    return drawn.shouldBeInstanceOf<TextRaster.Drawn<ByteArray>>().pixels
  }

  private fun plainCanvasRead(ink: Int): ByteArray {
    val canvas = OffscreenCanvas(SIZE.width, SIZE.height)
    val context = checkNotNull(canvas.getContext(CONTEXT_2D))
    context.fillStyle = cssHexOf(ink)
    drawLines(context)
    return context
      .getImageData(0, 0, SIZE.width, SIZE.height)
      .data.buffer
      .toByteArray()
  }

  private fun drawLines(context: OverlayContext2D) {
    context.font = FONT
    context.textBaseline = ALPHABETIC
    LINES.forEachIndexed { index, line -> context.fillText(line, LINE_X, LINE_Y + index * LINE_ADVANCE) }
  }

  private fun sampleAt(
    samples: ShortArray,
    texel: Int,
  ): Int = samples[texel + ALPHA].toInt() and SAMPLE_MASK

  private fun alphaOf(
    codes: ByteArray,
    texel: Int,
  ): Int = sampleOfCode(codes[texel + ALPHA].toInt() and BYTE)

  private fun Int.hex(): String = toUInt().toString(HEX)

  private fun cssHexOf(ink: Int): String = "#${(ink and RGB_MASK).toString(HEX).padStart(HEX_DIGITS, '0')}"

  private fun alphasOf(codes: ByteArray): List<Byte> = codes.filterIndexed { index, _ -> index % CHANNELS == ALPHA }

  private companion object {
    val INKS = listOf(0xFF000000.toInt(), 0xFF3060C0.toInt())

    const val TRANSLUCENT_INK = 0x803060C0.toInt()

    const val WHITE = 0xFFFFFFFF.toInt()

    val SIZE = Size(360, 120)
    val WIDE = SIZE.width.toLong()
    val TALL = SIZE.height.toLong()
    val LINES = listOf("Hamburgefonts", "quick jigsaw")
    const val FONT = "40px sans-serif"
    const val ALPHABETIC = "alphabetic"
    const val LINE_X = 3.25
    const val LINE_Y = 44.5
    const val LINE_ADVANCE = 52.0

    const val TINY_TILE_SIDE = 7

    const val TALL_COLUMN = 9000

    val FRAME = Size(1280, 720)

    val LONG_STYLE = TextStyle(fontSize = 0.01f)
    val LONG_TEXT = List(10_000) { "i" }.joinToString("\n")

    const val NO_SIDE_LIMIT = Int.MAX_VALUE

    const val CHANNELS = 4
    const val ALPHA = 3
    const val BYTE = 0xFF
    const val RGB_MASK = 0xFFFFFF
    const val HEX = 16
    const val HEX_DIGITS = 6
    const val SHOWN = 8
  }
}
