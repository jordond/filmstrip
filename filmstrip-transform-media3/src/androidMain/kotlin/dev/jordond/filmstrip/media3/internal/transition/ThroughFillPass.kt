package dev.jordond.filmstrip.media3.internal.transition

import android.content.Context
import androidx.media3.common.util.GlProgram
import androidx.media3.effect.GlEffect
import androidx.media3.effect.GlShaderProgram
import dev.jordond.filmstrip.color.ArgbColor
import dev.jordond.filmstrip.edit.TrackContent
import dev.jordond.filmstrip.edit.outputSlotOf
import dev.jordond.filmstrip.effects.media3BlendLightGlsl
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media.HdrTransfer
import dev.jordond.filmstrip.media3.internal.FullFramePass
import dev.jordond.filmstrip.media3.internal.fill.fillComponents
import dev.jordond.filmstrip.motion.Easing
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedComposition
import dev.jordond.filmstrip.transform.internal.resolve.TransitionPartner
import dev.jordond.filmstrip.transform.internal.transitionProgressAt
import kotlin.time.Duration.Companion.microseconds

internal data class ThroughFillEdge(
  val slots: LongRange,
  val easing: Easing,
  val color: ArgbColor,
  val colourIsLater: Boolean,
)

internal data class ThroughFillMix(
  val progress: Double,
  val colourIsLater: Boolean,
  val color: ArgbColor,
)

internal data class ThroughFillPass(
  val edges: List<ThroughFillEdge>,
  val frameRate: FrameRate,
  val transfer: HdrTransfer?,
) : GlEffect {
  fun mixAt(presentationTimeUs: Long): ThroughFillMix? {
    val slot = outputSlotOf(presentationTimeUs.microseconds, frameRate)
    val edge = edges.firstOrNull { slot in it.slots } ?: return null
    return ThroughFillMix(transitionProgressAt(slot, edge.slots, edge.easing), edge.colourIsLater, edge.color)
  }

  fun fragmentShader(useHdr: Boolean): String =
    when (val held = transfer.takeIf { useHdr }) {
      null -> CODE_MIX_SHADER
      else -> lightMixShader(media3BlendLightGlsl(held))
    }

  override fun toGlShaderProgram(
    context: Context,
    useHdr: Boolean,
  ): GlShaderProgram {
    val held = transfer.takeIf { useHdr }
    return FullFramePass(useHdr, fragmentShader(useHdr), beforeDraw = { write(mixAt(it), held) })
  }
}

internal fun ResolvedComposition.throughFillPass(): ThroughFillPass? {
  val track = tracks.firstOrNull { it.content != TrackContent.Audio } ?: return null
  val edges =
    track.clips
      .flatMap { clip ->
        listOfNotNull(
          clip.transitionIn?.let { it to false },
          clip.transitionOut?.let { it to true },
        )
      }.filter { (edge, _) -> !edge.slots.isEmpty() }
      .map { (edge, colourIsLater) ->
        val partner = edge.partner
        check(partner is TransitionPartner.Colour) { "A backend that draws a clip partner is not opted in yet." }
        ThroughFillEdge(edge.slots, edge.easing, partner.color, colourIsLater)
      }
  return if (edges.isEmpty()) null else ThroughFillPass(edges, output.frameRate, hdrTransfer)
}

private fun GlProgram.write(
  mix: ThroughFillMix?,
  held: HdrTransfer?,
) {
  setFloatsUniform("uColour", fillComponents(mix?.color ?: ArgbColor.Black, held))
  setFloatUniform("uProgress", (mix?.progress ?: 0.0).toFloat())
  setFloatUniform("uColourIsLater", if (mix == null || mix.colourIsLater) 1f else 0f)
}

private val CODE_MIX_SHADER =
  """
  #version 100
  precision highp float;
  uniform sampler2D uTexSampler;
  uniform vec3 uColour;
  uniform float uProgress;
  uniform float uColourIsLater;
  varying vec2 vTexSamplingCoord;
  void main() {
    vec3 frame = texture2D(uTexSampler, vTexSamplingCoord).rgb;
    vec3 from = mix(uColour, frame, uColourIsLater);
    vec3 to = mix(frame, uColour, uColourIsLater);
    gl_FragColor = vec4(from + (to - from) * uProgress, 1.0);
  }
  """.trimIndent()

private fun lightMixShader(blendLight: String): String =
  """
  #version 100
  precision highp float;
  uniform sampler2D uTexSampler;
  uniform vec3 uColour;
  uniform float uProgress;
  uniform float uColourIsLater;
  varying vec2 vTexSamplingCoord;
  $blendLight
  void main() {
    vec3 frame = toBlendLight(texture2D(uTexSampler, vTexSamplingCoord).rgb);
    vec3 colour = toBlendLight(uColour);
    vec3 from = mix(colour, frame, uColourIsLater);
    vec3 to = mix(frame, colour, uColourIsLater);
    gl_FragColor = vec4(fromBlendLight(from + (to - from) * uProgress), 1.0);
  }
  """.trimIndent()
