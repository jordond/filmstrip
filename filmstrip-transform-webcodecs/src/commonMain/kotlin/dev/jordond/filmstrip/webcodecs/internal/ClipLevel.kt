package dev.jordond.filmstrip.webcodecs.internal

import dev.jordond.filmstrip.effect.WebGlOverlay
import dev.jordond.filmstrip.effect.WebGlPass
import dev.jordond.filmstrip.effect.WebGlStep
import dev.jordond.filmstrip.geometry.Fill
import dev.jordond.filmstrip.geometry.NormalizedRect
import dev.jordond.filmstrip.transform.internal.geometry.CanvasPlacement

internal class ClipLevel(
  val matrix: TextureMatrix,
  val box: FloatArray,
  val outside: FloatArray,
  val isBars: Boolean,
) {
  fun withClearBars(): ClipLevel = if (isBars) ClipLevel(matrix, box, CLEAR, isBars) else this

  companion object {
    val CLEAR = floatArrayOf(0f, 0f, 0f, 0f)
    val BLACK = floatArrayOf(0f, 0f, 0f, 1f)
    val UNIT_BOX = floatArrayOf(0f, 0f, 1f, 1f)
  }
}

internal class CanvasCut(
  val index: Int,
  val content: NormalizedRect,
  val bars: FloatArray,
) {
  val box: FloatArray get() = floatArrayOf(content.left, 1f - content.bottom, content.right, 1f - content.top)

  val canvasToContent: FloatArray
    get() =
      floatArrayOf(
        1f / content.width,
        0f,
        0f,
        0f,
        1f / content.height,
        0f,
        -content.left / content.width,
        -(1f - content.bottom) / content.height,
        1f,
      )

  companion object {
    fun of(
      index: Int,
      canvas: CanvasPlacement,
      fill: Fill,
    ): CanvasCut =
      CanvasCut(index, canvas.contentInCanvas, if (fill is Fill.Blurred) ClipLevel.BLACK else ClipLevel.CLEAR)
  }
}

internal class ClipPassStage(
  val matrix: TextureMatrix,
  val colorMatrix: FloatArray,
  val levels: List<ClipLevel>,
  val cornersTested: Boolean,
  val width: Int,
  val height: Int,
  val passes: List<WebGlPass>,
  val overlays: List<WebGlOverlay>,
  val overlayMatrix: TextureMatrix,
  val passesOverOverlays: List<WebGlPass>,
)

internal val BARS_OVER_BLACK: WebGlPass =
  WebGlPass(
    "filmstrip.barsOverBlack",
    listOf(
      WebGlStep(
        name = "bars",
        fragmentSource =
          """
          #version 300 es
          precision highp float;
          uniform sampler2D uFrame;
          in vec2 vUv;
          out vec4 fragColor;
          void main() {
            vec4 texel = texture(uFrame, vUv);
            fragColor = vec4(texel.rgb * texel.a, 1.0);
          }
          """.trimIndent(),
        reads = mapOf("uFrame" to WebGlStep.INPUT),
      ) { _, _, _ -> emptyMap() },
    ),
  )
