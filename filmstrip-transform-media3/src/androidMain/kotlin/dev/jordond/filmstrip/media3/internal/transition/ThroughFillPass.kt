@file:OptIn(ExperimentalFilmstripApi::class)

package dev.jordond.filmstrip.media3.internal.transition

import android.content.Context
import androidx.media3.common.util.GlProgram
import androidx.media3.effect.GlEffect
import androidx.media3.effect.GlShaderProgram
import dev.jordond.filmstrip.ExperimentalFilmstripApi
import dev.jordond.filmstrip.color.ArgbColor
import dev.jordond.filmstrip.edit.TrackContent
import dev.jordond.filmstrip.edit.TransitionEdge
import dev.jordond.filmstrip.edit.TransitionKind
import dev.jordond.filmstrip.edit.outputSlotOf
import dev.jordond.filmstrip.effects.media3BlendLightGlsl
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media.HdrTransfer
import dev.jordond.filmstrip.media3.internal.FullFramePass
import dev.jordond.filmstrip.media3.internal.fill.fillComponents
import dev.jordond.filmstrip.media3.internal.route.Media3Route
import dev.jordond.filmstrip.motion.Easing
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedComposition
import dev.jordond.filmstrip.transform.internal.resolve.TransitionPartner
import dev.jordond.filmstrip.transform.internal.slideOffsetPx
import dev.jordond.filmstrip.transform.internal.transitionProgressAt
import dev.jordond.filmstrip.transform.internal.wipeEdgePx
import kotlin.time.Duration.Companion.microseconds

internal data class ThroughFillEdge(
  val slots: LongRange,
  val easing: Easing,
  val color: ArgbColor,
  val colourIsLater: Boolean,
  val kind: TransitionKind,
)

internal data class ThroughFillMix(
  val progress: Double,
  val colourIsLater: Boolean,
  val color: ArgbColor,
  val kind: TransitionKind,
)

internal enum class ThroughFillMode { Mix, Wipe, Slide, Push }

internal data class ThroughFillGeometry(
  val mode: ThroughFillMode,
  val vertical: Boolean,
  val reversed: Boolean,
  val extentPx: Int,
  val edgePx: Int,
)

internal fun ThroughFillMix?.geometryIn(
  width: Int,
  height: Int,
): ThroughFillGeometry {
  val mix = this ?: return mixGeometry(width)
  return when (val kind = mix.kind) {
    TransitionKind.Dissolve -> {
      mixGeometry(width)
    }
    is TransitionKind.FadeThrough -> {
      mixGeometry(width)
    }
    is TransitionKind.Wipe -> {
      edgeGeometry(ThroughFillMode.Wipe, kind.from, width, height) { wipeEdgePx(mix.progress, it) }
    }
    is TransitionKind.Slide -> {
      edgeGeometry(ThroughFillMode.Slide, kind.from, width, height) { slideOffsetPx(mix.progress, it) }
    }
    is TransitionKind.Push -> {
      edgeGeometry(ThroughFillMode.Push, kind.from, width, height) { slideOffsetPx(mix.progress, it) }
    }
    else -> {
      error("No through fill geometry for transition kind $kind.")
    }
  }
}

private fun mixGeometry(width: Int): ThroughFillGeometry =
  ThroughFillGeometry(ThroughFillMode.Mix, false, false, width, 0)

private inline fun edgeGeometry(
  mode: ThroughFillMode,
  from: TransitionEdge,
  width: Int,
  height: Int,
  edgeAt: (extent: Int) -> Int,
): ThroughFillGeometry {
  val vertical = from == TransitionEdge.Top || from == TransitionEdge.Bottom
  val reversed = from == TransitionEdge.End || from == TransitionEdge.Bottom
  val extent = if (vertical) height else width
  return ThroughFillGeometry(mode, vertical, reversed, extent, edgeAt(extent))
}

internal data class ThroughFillPass(
  val edges: List<ThroughFillEdge>,
  val frameRate: FrameRate,
  val transfer: HdrTransfer?,
  val keepsAlpha: Boolean = false,
) : GlEffect {
  fun mixAt(presentationTimeUs: Long): ThroughFillMix? {
    val slot = outputSlotOf(presentationTimeUs.microseconds, frameRate)
    val edge = edges.firstOrNull { slot in it.slots } ?: return null
    return ThroughFillMix(
      transitionProgressAt(slot, edge.slots, edge.easing),
      edge.colourIsLater,
      edge.color,
      edge.kind,
    )
  }

  fun fragmentShader(useHdr: Boolean): String =
    when (val held = transfer.takeIf { useHdr }) {
      null -> {
        if (keepsAlpha) layeredThroughFillShader("", "", "") else CODE_MIX_SHADER
      }
      else -> {
        val light = media3BlendLightGlsl(held)
        if (keepsAlpha) layeredThroughFillShader(light, "toBlendLight", "fromBlendLight") else lightMixShader(light)
      }
    }

  override fun toGlShaderProgram(
    context: Context,
    useHdr: Boolean,
  ): GlShaderProgram {
    val held = transfer.takeIf { useHdr }
    return FullFramePass(
      useHdr,
      fragmentShader(useHdr),
      beforeSizedDraw = { time, width, height -> write(mixAt(time), held, width, height) },
    )
  }
}

internal fun ResolvedComposition.throughFillPass(
  route: Media3Route,
  trackIndex: Int? = null,
): ThroughFillPass? {
  val track = trackIndex?.let { tracks[it] } ?: tracks.firstOrNull { it.content != TrackContent.Audio } ?: return null
  val edges =
    track.clips
      .flatMap { clip ->
        listOfNotNull(
          clip.transitionIn?.let { it to false },
          clip.transitionOut?.let { it to true },
        )
      }.filter { (edge, _) -> !edge.slots.isEmpty() }
      .mapNotNull { (edge, colourIsLater) ->
        when (val partner = edge.partner) {
          is TransitionPartner.Colour -> {
            ThroughFillEdge(edge.slots, edge.easing, partner.color, colourIsLater, edge.kind)
          }
          TransitionPartner.Beneath -> {
            check(track.layer != null) { "A layer edge is not drawn by a through fill pass." }
            null
          }
          is TransitionPartner.Clip -> {
            check(route == Media3Route.TwoInput) { CLIP_PARTNER_ON_ONE_INPUT }
            null
          }
        }
      }
  return if (edges.isEmpty()) null else ThroughFillPass(edges, output.frameRate, hdrTransfer, track.layer != null)
}

private fun GlProgram.write(
  mix: ThroughFillMix?,
  held: HdrTransfer?,
  width: Int,
  height: Int,
) {
  val geometry = mix.geometryIn(width, height)
  setFloatsUniform("uColour", fillComponents(mix?.color ?: ArgbColor.Black, held))
  setFloatUniform("uProgress", (mix?.progress ?: 0.0).toFloat())
  setFloatsUniform("uSize", floatArrayOf(width.toFloat(), height.toFloat()))
  setFloatUniform("uMode", geometry.mode.ordinal.toFloat())
  setFloatUniform("uVertical", if (geometry.vertical) 1f else 0f)
  setFloatUniform("uReversed", if (geometry.reversed) 1f else 0f)
  setFloatUniform("uExtent", geometry.extentPx.toFloat())
  setFloatUniform("uEdge", geometry.edgePx.toFloat())
  setFloatUniform("uColourIsLater", if (mix == null || mix.colourIsLater) 1f else 0f)
}

private val CODE_MIX_SHADER =
  throughFillShader(
    blendLight = "",
    mixLines =
      listOf(
        "vec3 frame = texture2D(uTexSampler, vTexSamplingCoord).rgb;",
        "vec3 from = mix(uColour, frame, uColourIsLater);",
        "vec3 to = mix(frame, uColour, uColourIsLater);",
        "gl_FragColor = vec4(from + (to - from) * uProgress, 1.0);",
      ),
  )

private fun lightMixShader(blendLight: String): String =
  throughFillShader(
    blendLight = blendLight,
    mixLines =
      listOf(
        "vec3 frame = toBlendLight(texture2D(uTexSampler, vTexSamplingCoord).rgb);",
        "vec3 colour = toBlendLight(uColour);",
        "vec3 from = mix(colour, frame, uColourIsLater);",
        "vec3 to = mix(frame, colour, uColourIsLater);",
        "gl_FragColor = vec4(fromBlendLight(from + (to - from) * uProgress), 1.0);",
      ),
  )

private fun throughFillShader(
  blendLight: String,
  mixLines: List<String>,
): String =
  """
  #version 100
  precision highp float;
  uniform sampler2D uTexSampler;
  uniform vec3 uColour;
  uniform float uProgress;
  uniform float uColourIsLater;
  uniform vec2 uSize;
  uniform float uMode;
  uniform float uVertical;
  uniform float uReversed;
  uniform float uExtent;
  uniform float uEdge;
  varying vec2 vTexSamplingCoord;
  $blendLight
  vec3 frameAt(float along, vec2 pixel) {
    float a = uReversed > 0.5 ? uExtent - 1.0 - along : along;
    vec2 at = uVertical > 0.5 ? vec2(pixel.x, uSize.y - 1.0 - a) : vec2(a, pixel.y);
    return texture2D(uTexSampler, (at + 0.5) / uSize).rgb;
  }
  void main() {
    if (uMode < 0.5) {
${mixLines.joinToString("\n")}
      return;
    }
    vec2 pixel = floor(vTexSamplingCoord * uSize);
    float row = uSize.y - 1.0 - pixel.y;
    float along = uVertical > 0.5 ? row : pixel.x;
    float d = uReversed > 0.5 ? uExtent - 1.0 - along : along;
    bool laterSide = d < uEdge;
    float shift = uMode > 1.5 ? uExtent - uEdge : 0.0;
    float away = uMode > 2.5 ? uEdge : 0.0;
    float sourceD = laterSide ? d + shift : d - away;
    bool colourHere = laterSide ? uColourIsLater > 0.5 : uColourIsLater < 0.5;
    vec3 picked = colourHere ? uColour : frameAt(sourceD, pixel);
    gl_FragColor = vec4(picked, 1.0);
  }
  """.trimIndent()

private fun layeredThroughFillShader(
  blendLight: String,
  toLight: String,
  fromLight: String,
): String {
  val into = if (toLight.isEmpty()) "colour" else "$toLight(colour)"
  val back = if (fromLight.isEmpty()) "colour" else "$fromLight(colour)"
  return """
    #version 100
    precision highp float;
    uniform sampler2D uTexSampler;
    uniform vec3 uColour;
    uniform float uProgress;
    uniform float uColourIsLater;
    uniform vec2 uSize;
    uniform float uMode;
    uniform float uVertical;
    uniform float uReversed;
    uniform float uExtent;
    uniform float uEdge;
    varying vec2 vTexSamplingCoord;
    $blendLight
    vec3 inLight(vec3 colour) {
      return $into;
    }
    vec3 outOfLight(vec3 colour) {
      return $back;
    }
    vec4 frameAt(float along, vec2 pixel) {
      float a = uReversed > 0.5 ? uExtent - 1.0 - along : along;
      vec2 at = uVertical > 0.5 ? vec2(pixel.x, uSize.y - 1.0 - a) : vec2(a, pixel.y);
      return texture2D(uTexSampler, (at + 0.5) / uSize);
    }
    void main() {
      if (uMode < 0.5) {
        vec4 frame = texture2D(uTexSampler, vTexSamplingCoord);
        float fromAlpha = mix(1.0, frame.a, uColourIsLater);
        float toAlpha = mix(frame.a, 1.0, uColourIsLater);
        vec3 frameLight = inLight(frame.rgb);
        vec3 colour = inLight(uColour);
        vec3 from = mix(colour, frameLight, uColourIsLater);
        vec3 to = mix(frameLight, colour, uColourIsLater);
        vec3 shownFrom = fromAlpha > 0.0 ? from : to;
        vec3 shownTo = toAlpha > 0.0 ? to : from;
        gl_FragColor =
          vec4(outOfLight(shownFrom + (shownTo - shownFrom) * uProgress), fromAlpha + (toAlpha - fromAlpha) * uProgress);
        return;
      }
      vec2 pixel = floor(vTexSamplingCoord * uSize);
      float row = uSize.y - 1.0 - pixel.y;
      float along = uVertical > 0.5 ? row : pixel.x;
      float d = uReversed > 0.5 ? uExtent - 1.0 - along : along;
      bool laterSide = d < uEdge;
      float shift = uMode > 1.5 ? uExtent - uEdge : 0.0;
      float away = uMode > 2.5 ? uEdge : 0.0;
      float sourceD = laterSide ? d + shift : d - away;
      bool colourHere = laterSide ? uColourIsLater > 0.5 : uColourIsLater < 0.5;
      vec4 picked = colourHere ? vec4(uColour, 1.0) : frameAt(sourceD, pixel);
      gl_FragColor = picked;
    }
    """.trimIndent()
}

private const val CLIP_PARTNER_ON_ONE_INPUT =
  "A transition between two clips reached the one video input route, which its route limit refuses."
