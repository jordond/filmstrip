package dev.jordond.filmstrip.effects.overlay

import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.picture.PICTURE_PEAK_CEILING
import dev.jordond.filmstrip.picture.heif.assemblyFrameBudget
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.test.runTest
import kotlin.math.sqrt
import kotlin.test.Test

class WebDecodedExtentTest {
  private fun extent(
    coded: Size,
    display: Size = coded,
    visible: Size = coded,
  ) = FrameExtent(coded, display, visible)

  @Test
  fun aFrameTheSizeTheFileDeclaredPasses() {
    decodedExtentRefusal(extent(Size(64, 64)), Size(64, 64)) shouldBe null
  }

  @Test
  fun aCodedFrameLargerThanItsCroppedSizePasses() {
    decodedExtentRefusal(extent(Size(72, 72), Size(64, 64), Size(64, 64)), Size(64, 64)) shouldBe null
  }

  @Test
  fun aFrameLargerThanDeclaredIsRefused() {
    decodedExtentRefusal(extent(Size(4096, 4096)), Size(16, 16)).shouldBeInstanceOf<String>()
  }

  @Test
  fun aVisibleSizeLargerThanDeclaredIsRefusedWhenCodedFits() {
    decodedExtentRefusal(extent(Size(64, 64), visible = Size(64, 128)), Size(64, 64)).shouldBeInstanceOf<String>()
  }

  @Test
  fun aTurnedFrameOfTheDeclaredSizePasses() {
    decodedExtentRefusal(extent(Size(50, 100)), Size(100, 50)) shouldBe null
  }

  @Test
  fun aFrameOverTheBudgetIsRefusedWithNoDeclaredSize() {
    decodedExtentRefusal(extent(Size(20000, 20000)), null).shouldBeInstanceOf<String>()
  }

  @Test
  fun aFrameInTheMiddleOfTheBudgetPasses() {
    decodedExtentRefusal(extent(Size(8000, 8000)), null) shouldBe null
    decodedExtentRefusal(extent(Size(12000, 12000)), null).shouldBeInstanceOf<String>()
  }

  @Test
  fun aSizeWhoseAreaOverflowsAnIntIsRefused() {
    fitsBudget(Size(Int.MAX_VALUE, Int.MAX_VALUE), PICTURE_PEAK_CEILING) shouldBe false
    decodedExtentRefusal(extent(Size(Int.MAX_VALUE, Int.MAX_VALUE)), null).shouldBeInstanceOf<String>()
  }

  @Test
  fun aGridWhoseTilesOverflowTheBudgetIsRefused() {
    val tile = Size(Int.MAX_VALUE, Int.MAX_VALUE)
    gridTotalRefusal(listOf(tile, tile, tile, tile), Size(64, 64)).shouldBeInstanceOf<String>()
    sumFitsBudget(List(1000) { Size(10000, 10000) }, PICTURE_PEAK_CEILING) shouldBe false
  }

  @Test
  fun aGridWhoseCanvasOverflowsIsRefused() {
    gridTotalRefusal(listOf(Size(64, 64)), Size(Int.MAX_VALUE, Int.MAX_VALUE)).shouldBeInstanceOf<String>()
    gridTotalRefusal(List(4) { Size(64, 64) }, Size(128, 128)) shouldBe null
  }

  @Test
  fun aTileThatPassesTheAssemblyCountButNotTheConversionCountIsRefused() {
    val canvas = Size(8000, 8000)
    val tile = Size(8000, 8000)
    val assemblyBudget = assemblyFrameBudget(canvas)
    fitsBudget(tile, assemblyBudget) shouldBe true
    heicTileRefusal(listOf(tile), canvas).shouldBeInstanceOf<String>()
  }

  @Test
  fun aTileInTheMiddleOfTheConversionBudgetPasses() {
    val canvas = Size(4032, 3024)
    heicTileRefusal(listOf(canvas), canvas) shouldBe null
    val budget = assemblyFrameBudget(Size(6000, 6000))
    val edge = sqrt((budget / TILE_CONVERSION_TEXEL_BYTES).toDouble()).toInt()
    heicTileRefusal(listOf(Size(edge, edge)), Size(6000, 6000)) shouldBe null
    heicTileRefusal(listOf(Size(edge + 1, edge + 1)), Size(6000, 6000)).shouldBeInstanceOf<String>()
  }

  @Test
  fun aBitmapLargerThanItsHeaderIsRefusedAndClosed() =
    runTest {
      val bitmap = bitmapOf(pngOf(Size(8, 8)))
      val refusal = bitmap.refusalWithin(Size(4, 4))

      refusal.shouldBeInstanceOf<String>()
      bitmap.width shouldBe 0
    }
}
