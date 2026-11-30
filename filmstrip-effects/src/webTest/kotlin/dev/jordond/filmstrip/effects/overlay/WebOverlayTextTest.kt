package dev.jordond.filmstrip.effects.overlay

import dev.jordond.filmstrip.effect.EffectResolution
import dev.jordond.filmstrip.effects.BuiltInEffectResolver
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.style.TextStyle
import io.kotest.assertions.withClue
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlin.test.Test

/**
 * Text overlays in the browser: how a line wraps and a plate pads, the cap height, and the font families
 * that parse.
 */
class WebOverlayTextTest : WebOverlayCase() {
  @Test
  fun textWiderThanTheWrapWidthBreaksAtTheSpace() {
    val hello = drawnText("Hello", WIDE, FRAME).size
    val whole = drawnText(HELLO_WORLD, WIDE, FRAME).size

    val style = TextStyle(maxWidth = (hello.width + whole.width) / 2f / FRAME.width)
    val wrap = style.wrapWidthOn(FRAME)
    withClue("wrap $wrap between ${hello.width} and ${whole.width}") {
      (wrap in hello.width until whole.width) shouldBe true
    }

    val raster = drawnText(HELLO_WORLD, style, FRAME)

    raster.lines shouldBe listOf("Hello", "world")
    withClue("a ${raster.size.width} wide raster outgrew its $wrap wrap") { (raster.size.width <= wrap) shouldBe true }
    // The block is rounded up once rather than per line.
    withClue("two lines stand ${raster.size}") {
      (raster.size.height in 2 * hello.height - 1..2 * hello.height) shouldBe true
    }
  }

  @Test
  fun aWordWiderThanTheLineSplitsBetweenGraphemesAndANewlineBreaks() {
    // A base letter and a combining accent, two code units drawn as one grapheme.
    val accented = "e\u0301"
    val word = accented.repeat(3)

    val lines = wrapLines("$word\nok", width = 2 * accented.length) { it.length.toDouble() }

    lines shouldBe listOf(accented.repeat(2), accented, "ok")
  }

  @Test
  fun aPlateWidensTheRasterByItsPaddingOnEverySide() {
    val plated = TextStyle(backgroundColor = BLACK)

    val without = drawnText(HELLO_WORLD, TextStyle(), FRAME).size
    val with = drawnText(HELLO_WORLD, plated, FRAME).size

    val padding = plated.platePaddingOn(FRAME)
    (padding > 0) shouldBe true
    with shouldBe Size(without.width + 2 * padding, without.height + 2 * padding)
  }

  @Test
  fun capitalsStandAtTheStylesCapHeight() {
    val style = TextStyle()

    val raster = drawnText("H", style, FRAME)

    val cap = style.capHeightOn(FRAME)
    withClue("capitals stand ${raster.capHeight} for $cap") { (raster.capHeight in cap - 1f..cap + 1f) shouldBe true }
  }

  @Test
  fun aFamilyThatIsNoCssIdentifierStillParses() {
    val style = TextStyle(resolvedFontFamily = ODD_FAMILY)

    BuiltInEffectResolver()
      .resolve(
        TextOverlay(HELLO_WORLD, style),
        CAPABILITIES,
        ATTRIBUTES,
      ).shouldBeInstanceOf<EffectResolution.Resolved>()
    assertTheFontParses(style, "1 Weird, ", "Font")
  }

  @Test
  fun aFamilyHoldingANewlineStillParses() {
    assertTheFontParses(TextStyle(resolvedFontFamily = "Line\nBreak"), "Line", "Break")
  }

  @Test
  fun textResolvesOnlyWhereTextRenderingIsAdvertised() {
    val text = TextOverlay(HELLO_WORLD)
    val resolver = BuiltInEffectResolver()

    resolver.resolve(text, NO_TEXT_CAPABILITIES, ATTRIBUTES).shouldBeInstanceOf<EffectResolution.Unsupported>()
    resolver.resolve(text, CAPABILITIES, ATTRIBUTES).shouldBeInstanceOf<EffectResolution.Resolved>()
  }

  @Test
  fun textDrawsAtWhatTheSharedFunctionsAnswerAcrossAFade() {
    val text = TextOverlay(HELLO_WORLD, animation = FADE)

    val overlay = overlayOf(BuiltInEffectResolver().resolve(text, CAPABILITIES, ATTRIBUTES))
    val base = text.placedOn(ATTRIBUTES.drawnTextSize(overlay.size))

    assertDrawsAcrossTheFade(text, overlay) { frame -> base.animatedBy(frame).rectOn(FRAME) }
  }

  // A shorthand the canvas cannot parse leaves the context on its 10px default, which stands a capital far below the
  // style's cap height, so capitals at that height mean the shorthand naming the family was the one drawn in. The
  // shorthand read back off a fresh canvas still holds every part of the family's name.
  private fun assertTheFontParses(
    style: TextStyle,
    vararg familyParts: String,
  ) {
    val raster = drawnText(HELLO_WORLD, style, FRAME)

    val cap = style.capHeightOn(FRAME)
    withClue("capitals stand ${raster.capHeight} for $cap") { (raster.capHeight in cap - 1f..cap + 1f) shouldBe true }
    val context = OffscreenCanvas(1, 1).getContext(CONTEXT_2D).shouldNotBeNull()
    context.font = raster.font
    val parsed = context.font
    familyParts.forEach {
      withClue("the font ${raster.font} parsed as $parsed, without $it") {
        (it in parsed) shouldBe true
      }
    }
  }
}
