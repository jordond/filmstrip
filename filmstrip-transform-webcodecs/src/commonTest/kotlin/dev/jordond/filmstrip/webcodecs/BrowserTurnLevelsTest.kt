package dev.jordond.filmstrip.webcodecs

import dev.jordond.filmstrip.effect.TURN_PROGRAM
import dev.jordond.filmstrip.effect.WebGlPass
import dev.jordond.filmstrip.effects.geometry.Rotate
import dev.jordond.filmstrip.effects.geometry.frameToSource
import dev.jordond.filmstrip.effects.geometry.turnedFrame
import dev.jordond.filmstrip.geometry.NormalizedRect
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.webcodecs.internal.CanvasCut
import dev.jordond.filmstrip.webcodecs.internal.TEX_MATRIX_UNIFORM
import dev.jordond.filmstrip.webcodecs.internal.isOffAxisTurn
import dev.jordond.filmstrip.webcodecs.internal.levelCountOf
import dev.jordond.filmstrip.webcodecs.internal.levelsOf
import io.kotest.assertions.withClue
import io.kotest.matchers.shouldBe
import kotlin.test.Test
import kotlin.time.Duration

class BrowserTurnLevelsTest {
  @Test
  fun onlyATurnOffTheQuartersIsOffAxis() {
    val fixed =
      mapOf(
        "crop" to CROP,
        "flip" to floatArrayOf(-1f, 0f, 0f, 0f, 1f, 0f, 1f, 0f, 1f),
        "pan" to floatArrayOf(0.5f, 0f, 0f, 0f, 0.5f, 0f, 0.5f, 0.5f, 1f),
        "quarter" to Rotate(90).frameToSource(FRAME),
        "half" to Rotate(180).frameToSource(FRAME),
        "three quarters" to Rotate(270).frameToSource(FRAME),
        "identity" to Rotate(0).frameToSource(FRAME),
      )
    for ((name, matrix) in fixed) withClue(name) { isOffAxisTurn(matrix) shouldBe false }
    for (degrees in listOf(10, 30, 135, 350)) {
      withClue("Rotate($degrees)") { isOffAxisTurn(Rotate(degrees).frameToSource(FRAME)) shouldBe true }
    }
  }

  @Test
  fun aCustomPassThatZoomsOutIsNotATurn() {
    val zoomOut = floatArrayOf(2f, 0f, 0f, 0f, 2f, 0f, -0.5f, -0.5f, 1f)
    val custom = WebGlPass("custom.zoom", mapOf(TEX_MATRIX_UNIFORM to zoomOut))

    isOffAxisTurn(zoomOut) shouldBe true
    isOffAxisTurn(custom) shouldBe false
    levelCountOf(listOf(pass(CROP), custom), canvases = 0) shouldBe 0
    levelsOf(listOf(pass(CROP), custom), emptyList()).levels shouldBe emptyList()
  }

  @Test
  fun aTimedPassIsNeverATurn() {
    isOffAxisTurn(WebGlPass("filmstrip.texture") { CROP }) shouldBe false
  }

  @Test
  fun aTurnAboveACropGetsALevelWhoseMatrixIsTheCrop() {
    val levels = levelsOf(listOf(pass(CROP), pass(TURN)), emptyList())

    levels.levels.size shouldBe 1
    val level = levels.levels.single()
    level.matrix.at(Duration.ZERO).toList() shouldBe CROP.toList()
    level.box.toList() shouldBe floatArrayOf(0f, 0f, 1f, 1f).toList()
    level.outside.toList() shouldBe floatArrayOf(0f, 0f, 0f, 1f).toList()
    levels.vertex.at(Duration.ZERO).toList() shouldBe TURN.toList()
    levels.cornersTested shouldBe false
  }

  @Test
  fun aTurnAloneHasNoLevelAndTestsTheTexture() {
    val levels = levelsOf(listOf(pass(TURN)), emptyList())

    levels.levels.size shouldBe 0
    levels.vertex.at(Duration.ZERO).toList() shouldBe TURN.toList()
    levels.cornersTested shouldBe true
  }

  @Test
  fun twoTurnsKeepTheInnerOneAsALevel() {
    val outer = Rotate(20).frameToSource(Rotate(30).turnedFrame(FRAME))
    val levels = levelsOf(listOf(pass(TURN), pass(outer)), emptyList())

    levels.levels.size shouldBe 1
    levels.levels
      .single()
      .matrix
      .at(Duration.ZERO)
      .toList() shouldBe TURN.toList()
    levels.vertex.at(Duration.ZERO).toList() shouldBe outer.toList()
    levels.cornersTested shouldBe true
  }

  @Test
  fun aCanvasLevelSitsInsideTheTurnAboveIt() {
    val levels = levelsOf(listOf(pass(CROP), pass(TURN)), listOf(CanvasCut(0, CONTENT, SLATE_BARS)))

    levels.levels.size shouldBe 2
    val (canvas, turn) = levels.levels
    canvas.isBars shouldBe true
    canvas.box.toList() shouldBe
      floatArrayOf(CONTENT.left, 1f - CONTENT.bottom, CONTENT.right, 1f - CONTENT.top).toList()
    canvas.outside.toList() shouldBe SLATE_BARS.toList()
    turn.isBars shouldBe false
    turn.matrix.at(Duration.ZERO).toList() shouldBe IDENTITY.toList()
    levels.vertex.at(Duration.ZERO).toList() shouldBe TURN.toList()
  }

  @Test
  fun aCanvasAboveATurnTestsTheTexture() {
    val levels = levelsOf(listOf(pass(TURN), pass(CROP)), listOf(CanvasCut(1, CONTENT, SLATE_BARS)))

    levels.levels.size shouldBe 1
    levels.cornersTested shouldBe true
    levels.vertex.at(Duration.ZERO).toList() shouldBe IDENTITY.toList()
  }

  @Test
  fun aStageClearsTheBarsAndKeepsTheCorners() {
    val levels = levelsOf(listOf(pass(CROP), pass(TURN)), listOf(CanvasCut(0, CONTENT, SLATE_BARS)))

    val (canvas, turn) = levels.levels.map { it.withClearBars() }

    canvas.outside.toList() shouldBe floatArrayOf(0f, 0f, 0f, 0f).toList()
    turn.outside.toList() shouldBe floatArrayOf(0f, 0f, 0f, 1f).toList()
  }

  @Test
  fun everyLevelIsCountedAndATurnAtTheFloorIsNot() {
    levelCountOf(listOf(pass(TURN)), canvases = 0) shouldBe 0
    levelCountOf(listOf(pass(CROP), pass(TURN), pass(TURN)), canvases = 2) shouldBe 4
    levelCountOf(listOf(pass(CROP), pass(Rotate(90).frameToSource(FRAME))), canvases = 1) shouldBe 1
  }

  private fun pass(matrix: FloatArray): WebGlPass =
    WebGlPass(
      if (matrix.contentEquals(CROP)) "filmstrip.texture" else TURN_PROGRAM,
      mapOf(TEX_MATRIX_UNIFORM to matrix),
    )

  private companion object {
    val FRAME = Size(200, 100)
    val TURN = Rotate(30).frameToSource(FRAME)
    val CROP = floatArrayOf(0.5f, 0f, 0f, 0f, 1f, 0f, 0.25f, 0f, 1f)
    val IDENTITY = floatArrayOf(1f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 1f)
    val CONTENT = NormalizedRect(0.1f, 0.25f, 0.9f, 0.75f)
    val SLATE_BARS = floatArrayOf(0.1f, 0.2f, 0.3f, 1f)
  }
}
