package dev.jordond.filmstrip.webcodecs.internal

import dev.jordond.filmstrip.effect.WebGlOverlay
import dev.jordond.filmstrip.effect.WebGlPass
import dev.jordond.filmstrip.effect.WebGlStep
import dev.jordond.filmstrip.geometry.Fill
import dev.jordond.filmstrip.transform.internal.geometry.CanvasPlacement

internal class ClipCanvas(
  val contentMatrix: TextureMatrix,
  val content: FloatArray,
  val bars: FloatArray,
) {
  fun withClearBars(): ClipCanvas = ClipCanvas(contentMatrix, content, CLEAR_BARS)

  companion object {
    fun of(
      toCrop: TextureMatrix,
      canvas: CanvasPlacement,
      fill: Fill,
    ): ClipCanvas {
      val rect = canvas.contentInCanvas
      val left = rect.left
      val bottom = 1f - rect.bottom
      val canvasToContent =
        floatArrayOf(
          1f / rect.width,
          0f,
          0f,
          0f,
          1f / rect.height,
          0f,
          -left / rect.width,
          -bottom / rect.height,
          1f,
        )
      return ClipCanvas(
        contentMatrix = toCrop.then(canvasToContent),
        content = floatArrayOf(left, bottom, rect.right, 1f - rect.top),
        bars = if (fill is Fill.Blurred) BLACK_BARS else CLEAR_BARS,
      )
    }

    private val CLEAR_BARS = floatArrayOf(0f, 0f, 0f, 0f)
    private val BLACK_BARS = floatArrayOf(0f, 0f, 0f, 1f)
  }
}

internal class ClipPassStage(
  val matrix: TextureMatrix,
  val colorMatrix: FloatArray,
  val canvases: List<ClipCanvas>,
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
