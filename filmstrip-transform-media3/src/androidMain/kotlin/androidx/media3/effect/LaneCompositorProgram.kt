package androidx.media3.effect

import android.opengl.GLES20
import androidx.media3.common.GlObjectsProvider
import androidx.media3.common.GlTextureInfo
import androidx.media3.common.VideoCompositorSettings
import androidx.media3.common.VideoFrameProcessingException
import androidx.media3.common.util.GlProgram
import androidx.media3.common.util.GlUtil
import dev.jordond.filmstrip.media.HdrTransfer
import dev.jordond.filmstrip.media3.internal.FRAME_VERTEX_SHADER
import dev.jordond.filmstrip.media3.internal.route.CODE_DIFFERENCES
import dev.jordond.filmstrip.media3.internal.route.EIGHT_BIT_CODES
import dev.jordond.filmstrip.media3.internal.route.FIRST_LANE
import dev.jordond.filmstrip.media3.internal.route.LaneCompositorSettings
import dev.jordond.filmstrip.media3.internal.route.LaneDraw
import dev.jordond.filmstrip.media3.internal.route.LaneDrawMode
import dev.jordond.filmstrip.media3.internal.route.LayerDraw
import dev.jordond.filmstrip.media3.internal.route.SECOND_LANE
import dev.jordond.filmstrip.media3.internal.route.dissolvedCodes
import dev.jordond.filmstrip.media3.internal.route.laneDrawAt
import dev.jordond.filmstrip.media3.internal.route.laneLightMixGlsl
import dev.jordond.filmstrip.media3.internal.route.layerSteps
import dev.jordond.filmstrip.media3.internal.route.primarySequenceOf
import java.nio.ByteBuffer

internal val laneCompositors: GlTextureFrameCompositor.Factory =
  GlTextureFrameCompositor.Factory { objects, working, errors, executor, downstream ->
    DefaultGlTextureFrameCompositor
      .Factory { LaneCompositorProgram(FrameProcessorUtils.useHighPrecisionColorComponents(working), objects) }
      .create(objects, working, errors, executor, downstream)
  }

internal class LaneCompositorProgram(
  private val highPrecision: Boolean,
  private val objects: GlObjectsProvider,
) : GlTextureFrameCompositor.CompositorGlProgram {
  private val drawer = LaneMixDrawer(highPrecision)
  private val layerDrawer = LayerMixDrawer(highPrecision)
  private val runs = arrayOfNulls<GlTextureInfo>(RUN_COUNT)

  override fun drawFrame(
    framesToComposite: List<GlTextureFrame>,
    outputTexture: GlTextureInfo,
  ) {
    val reference = framesToComposite.first()
    val settings = reference.metadata[DefaultGlFrameProcessor.KEY_COMPOSITOR_SETTINGS] as? VideoCompositorSettings
    val sequences =
      framesToComposite.associateBy { it.metadata[DefaultGlFrameProcessor.KEY_COMPOSITION_SEQUENCE_INDEX] as? Int }
    val first = checkNotNull(sequences[settings.primarySequenceOf(FIRST_LANE)]).glTextureInfo
    val second = (sequences[settings.primarySequenceOf(SECOND_LANE)]?.glTextureInfo ?: first)
    val width = outputTexture.width
    val height = outputTexture.height
    val draw = settings.laneDrawAt(reference.presentationTimeUs, width, height)
    val transfer = (settings as? LaneCompositorSettings)?.transfer.takeIf { highPrecision }
    val layers =
      (settings as? LaneCompositorSettings)
        ?.layerDrawsAt(reference.presentationTimeUs)
        ?.mapNotNull { layer ->
          val lanes =
            sequences[layer.sequence]?.glTextureInfo to layer.secondSequence?.let { sequences[it]?.glTextureInfo }
          if (lanes.first == null && lanes.second == null) null else layer to lanes
        }.orEmpty()

    var target = if (layers.isEmpty()) outputTexture else run(0, width, height)
    focus(target)
    drawer.draw(first.texId, second.texId, draw, width, height)
    layers.forEachIndexed { index, (layer, lanes) ->
      val below = target
      val picture = layerPicture(layer, lanes.first, lanes.second, width, height)
      target = if (index == layers.lastIndex) outputTexture else run((index + 1) % LAYER_TARGETS, width, height)
      focus(target)
      layerDrawer.draw(below.texId, picture, layer, width, height, index, transfer)
    }
  }

  private fun layerPicture(
    layer: LayerDraw,
    first: GlTextureInfo?,
    second: GlTextureInfo?,
    width: Int,
    height: Int,
  ): Int {
    val lanes = layer.lanes
    if (first == null || second == null || lanes == null) return checkNotNull(first ?: second).texId
    if (lanes.mode == LaneDrawMode.Show) return if (lanes.shownLane == FIRST_LANE) first.texId else second.texId
    focus(run(LAYER_RUN, width, height))
    drawer.draw(first.texId, second.texId, lanes, width, height)
    return run(LAYER_RUN, width, height).texId
  }

  override fun release() {
    try {
      try {
        drawer.release()
      } finally {
        try {
          layerDrawer.release()
        } finally {
          runs.forEach { it?.release() }
        }
      }
    } catch (failure: GlUtil.GlException) {
      throw VideoFrameProcessingException.from(failure)
    } finally {
      runs.fill(null)
    }
  }

  private fun run(
    index: Int,
    width: Int,
    height: Int,
  ): GlTextureInfo {
    val held = runs[index]
    if (held != null && held.width == width && held.height == height) return held
    held?.release()
    val texture = GlUtil.createTexture(width, height, highPrecision)
    return objects.createBuffersForTexture(texture, width, height).also { runs[index] = it }
  }

  private fun focus(target: GlTextureInfo) {
    GlUtil.focusFramebufferUsingCurrentContext(target.fboId, target.width, target.height)
    GlUtil.clearFocusedBuffers()
  }
}

internal class LayerMixDrawer(
  private val highPrecision: Boolean = false,
) {
  private val programs = HashMap<HdrTransfer?, GlProgram>()
  private val tables = ArrayList<StepsTable>()

  private fun copyPrecision() = if (highPrecision) "mediump" else "highp"

  fun draw(
    below: Int,
    layer: Int,
    draw: LayerDraw,
    width: Int,
    height: Int,
    index: Int = 0,
    transfer: HdrTransfer? = null,
  ) {
    val program = programs.getOrPut(transfer) { layerProgram(transfer) }
    GLES20.glDisable(GLES20.GL_BLEND)
    program.use()
    program.setSamplerTexIdUniform("uBelow", below, BELOW_UNIT)
    program.setSamplerTexIdUniform("uLayer", layer, LAYER_UNIT)
    program.setSamplerTexIdUniform(
      "uSteps",
      if (highPrecision) below else stepsTexture(index, draw.opacity),
      STEPS_UNIT,
    )
    program.setFloatUniform("uByCodes", if (highPrecision) 0f else 1f)
    program.setFloatUniform("uWeight", draw.opacity)
    program.setFloatUniform("uEdgeMode", draw.edge?.mode?.let { it.ordinal + 1f } ?: 0f)
    program.setFloatUniform("uVertical", if (draw.edge?.vertical == true) 1f else 0f)
    program.setFloatUniform("uSpanStart", (draw.edge?.span?.start ?: 0).toFloat())
    program.setFloatUniform("uSpanLength", (draw.edge?.span?.length ?: 0).toFloat())
    program.setFloatUniform("uShift", (draw.edge?.span?.shift ?: 0).toFloat())
    program.setFloatsUniform("uSize", floatArrayOf(width.toFloat(), height.toFloat()))
    program.setFloatsUniform(
      "uScissor",
      floatArrayOf(
        draw.scissor.left.toFloat(),
        draw.scissor.top.toFloat(),
        draw.scissor.right.toFloat(),
        draw.scissor.bottom.toFloat(),
      ),
    )
    program.bindAttributesAndUniforms()
    GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, QUAD_VERTICES)
    GlUtil.checkGlError()
  }

  fun release() {
    try {
      programs.values.forEach(GlProgram::delete)
      tables.forEach { GlUtil.deleteTexture(it.texture) }
    } finally {
      programs.clear()
      tables.clear()
    }
  }

  private fun layerProgram(transfer: HdrTransfer?): GlProgram =
    GlProgram(FRAME_VERTEX_SHADER, layerMixShader(laneLightMixGlsl(transfer), copyPrecision())).apply {
      setInternalTexturesRequireNearestSampling(true)
      setBufferAttribute(
        "aFramePosition",
        GlUtil.getNormalizedCoordinateBounds(),
        GlUtil.HOMOGENEOUS_COORDINATE_VECTOR_SIZE,
      )
    }

  private fun stepsTexture(
    index: Int,
    opacity: Float,
  ): Int {
    while (tables.size <= index) {
      val created = IntArray(1)
      GLES20.glGenTextures(1, created, 0)
      GlUtil.bindTexture(GLES20.GL_TEXTURE_2D, created[0], GLES20.GL_NEAREST)
      tables += StepsTable(created[0])
    }
    val table = tables[index]
    if (opacity != table.opacity) {
      GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, table.texture)
      GLES20.glPixelStorei(GLES20.GL_UNPACK_ALIGNMENT, 1)
      GLES20.glTexImage2D(
        GLES20.GL_TEXTURE_2D,
        0,
        GLES20.GL_LUMINANCE_ALPHA,
        CODE_DIFFERENCES,
        EIGHT_BIT_CODES,
        0,
        GLES20.GL_LUMINANCE_ALPHA,
        GLES20.GL_UNSIGNED_BYTE,
        ByteBuffer.wrap(layerSteps(opacity)),
      )
      table.opacity = opacity
    }
    return table.texture
  }

  private class StepsTable(
    val texture: Int,
  ) {
    var opacity = Float.NaN
  }

  private companion object {
    const val BELOW_UNIT = 0
    const val LAYER_UNIT = 1
    const val STEPS_UNIT = 2
    const val QUAD_VERTICES = 4
  }
}

private const val LAYER_TARGETS = 2

private const val LAYER_RUN = 2

private const val RUN_COUNT = 3

internal fun layerMixShader(
  lightMix: String,
  copy: String = "highp",
): String =
  """
  #version 100
  precision highp float;
  uniform sampler2D uBelow;
  uniform sampler2D uLayer;
  uniform sampler2D uSteps;
  uniform vec2 uSize;
  uniform vec4 uScissor;
  uniform float uByCodes;
  uniform float uWeight;
  uniform float uEdgeMode;
  uniform float uVertical;
  uniform float uSpanStart;
  uniform float uSpanLength;
  uniform float uShift;
  varying vec2 vTexSamplingCoord;
  $lightMix
  $copy vec4 texel(sampler2D frame, vec2 pixel) {
    return texture2D(frame, (pixel + 0.5) / uSize);
  }
  float code(float value) {
    return floor(value * 255.0 + 0.5);
  }
  float stepOf(float from, float to, float alpha) {
    vec2 at = vec2(to - from + 255.5, alpha + 0.5) / vec2(${CODE_DIFFERENCES}.0, ${EIGHT_BIT_CODES}.0);
    vec4 entry = texture2D(uSteps, at);
    return code(entry.r) + code(entry.a) * 256.0 - 255.0;
  }
  void main() {
    vec2 pixel = floor(vTexSamplingCoord * uSize);
    $copy vec4 below = texel(uBelow, pixel);
    float row = uSize.y - 1.0 - pixel.y;
    if (pixel.x < uScissor.x || pixel.x >= uScissor.z || row < uScissor.y || row >= uScissor.w) {
      gl_FragColor = below;
      return;
    }
    vec2 at = pixel;
    if (uEdgeMode > 0.5) {
      float along = uVertical > 0.5 ? row : pixel.x;
      float start = uVertical > 0.5 ? uScissor.y : uScissor.x;
      float d = along - start;
      if (d < uSpanStart || d >= uSpanStart + uSpanLength) {
        gl_FragColor = below;
        return;
      }
      if (uEdgeMode > 1.5) {
        float source = along - uShift;
        at = uVertical > 0.5 ? vec2(pixel.x, uSize.y - 1.0 - source) : vec2(source, pixel.y);
      }
    }
    $copy vec4 layer = texel(uLayer, at);
    if (uByCodes > 0.5) {
      vec3 from = vec3(code(below.r), code(below.g), code(below.b));
      vec3 to = vec3(code(layer.r), code(layer.g), code(layer.b));
      float alpha = code(layer.a);
      vec3 mixed = from + vec3(stepOf(from.r, to.r, alpha), stepOf(from.g, to.g, alpha), stepOf(from.b, to.b, alpha));
      gl_FragColor = vec4(mixed / 255.0, 1.0);
    } else {
      gl_FragColor = vec4(flushedLight(mixInLight(below.rgb, layer.rgb, uWeight * layer.a)), 1.0);
    }
  }
  """.trimIndent()

internal class LaneMixDrawer(
  private val highPrecision: Boolean,
) {
  private val programs = HashMap<HdrTransfer?, GlProgram>()
  private val codes = IntArray(1)
  private var codesProgress = Double.NaN

  private fun copyPrecision() = if (highPrecision) "mediump" else "highp"

  fun draw(
    first: Int,
    second: Int,
    draw: LaneDraw,
    width: Int,
    height: Int,
  ) {
    val program = programFor(draw.transfer.takeIf { highPrecision })
    GLES20.glDisable(GLES20.GL_BLEND)
    program.use()
    program.setSamplerTexIdUniform("uFirst", first, FIRST_UNIT)
    program.setSamplerTexIdUniform("uSecond", second, SECOND_UNIT)
    if (draw.mode == LaneDrawMode.Dissolve && !highPrecision) {
      program.setSamplerTexIdUniform("uCodes", codesTexture(draw.progress), CODES_UNIT)
    } else {
      program.setSamplerTexIdUniform("uCodes", first, CODES_UNIT)
    }
    program.write(draw, width, height)
    program.bindAttributesAndUniforms()
    GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, QUAD_VERTICES)
    GlUtil.checkGlError()
  }

  fun release() {
    try {
      programs.values.forEach(GlProgram::delete)
      if (codes[0] != 0) GlUtil.deleteTexture(codes[0])
    } catch (failure: GlUtil.GlException) {
      throw VideoFrameProcessingException.from(failure)
    } finally {
      programs.clear()
      codes[0] = 0
    }
  }

  private fun programFor(transfer: HdrTransfer?): GlProgram =
    programs.getOrPut(transfer) {
      GlProgram(FRAME_VERTEX_SHADER, laneMixShader(laneLightMixGlsl(transfer), copyPrecision())).apply {
        setInternalTexturesRequireNearestSampling(true)
        setBufferAttribute(
          "aFramePosition",
          GlUtil.getNormalizedCoordinateBounds(),
          GlUtil.HOMOGENEOUS_COORDINATE_VECTOR_SIZE,
        )
      }
    }

  private fun codesTexture(progress: Double): Int {
    if (codes[0] == 0) {
      GLES20.glGenTextures(1, codes, 0)
      GlUtil.bindTexture(GLES20.GL_TEXTURE_2D, codes[0], GLES20.GL_NEAREST)
    }
    if (progress != codesProgress) {
      GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, codes[0])
      GLES20.glPixelStorei(GLES20.GL_UNPACK_ALIGNMENT, 1)
      GLES20.glTexImage2D(
        GLES20.GL_TEXTURE_2D,
        0,
        GLES20.GL_LUMINANCE,
        EIGHT_BIT_CODES,
        EIGHT_BIT_CODES,
        0,
        GLES20.GL_LUMINANCE,
        GLES20.GL_UNSIGNED_BYTE,
        ByteBuffer.wrap(dissolvedCodes(progress)),
      )
      codesProgress = progress
    }
    return codes[0]
  }

  private fun GlProgram.write(
    draw: LaneDraw,
    width: Int,
    height: Int,
  ) {
    val geometry = draw.geometry
    setFloatsUniform("uSize", floatArrayOf(width.toFloat(), height.toFloat()))
    setFloatUniform("uMode", draw.mode.ordinal.toFloat())
    setFloatUniform("uShowFirst", if (draw.shownLane == FIRST_LANE) 1f else 0f)
    setFloatUniform("uIncomingFirst", if (draw.incomingLane == FIRST_LANE) 1f else 0f)
    setFloatUniform("uProgress", draw.progress.toFloat())
    setFloatUniform("uByCodes", if (highPrecision) 0f else 1f)
    setFloatUniform("uVertical", if (geometry?.vertical == true) 1f else 0f)
    setFloatUniform("uReversed", if (geometry?.reversed == true) 1f else 0f)
    setFloatUniform("uExtent", (geometry?.extentPx ?: width).toFloat())
    setFloatUniform("uEdge", (geometry?.edgePx ?: 0).toFloat())
    setFloatUniform("uOrigin", (geometry?.originPx ?: 0).toFloat())
    setFloatUniform("uKeepsAlpha", if (draw.keepsAlpha) 1f else 0f)
  }

  private companion object {
    const val FIRST_UNIT = 0
    const val SECOND_UNIT = 1
    const val CODES_UNIT = 2
    const val QUAD_VERTICES = 4
  }
}

internal fun laneMixShader(
  lightMix: String,
  copy: String = "highp",
): String =
  """
  #version 100
  precision highp float;
  uniform sampler2D uFirst;
  uniform sampler2D uSecond;
  uniform sampler2D uCodes;
  uniform vec2 uSize;
  uniform float uMode;
  uniform float uShowFirst;
  uniform float uIncomingFirst;
  uniform float uProgress;
  uniform float uByCodes;
  uniform float uVertical;
  uniform float uReversed;
  uniform float uExtent;
  uniform float uEdge;
  uniform float uOrigin;
  uniform float uKeepsAlpha;
  varying vec2 vTexSamplingCoord;
  $lightMix
  $copy vec4 texel(sampler2D lane, vec2 pixel) {
    return texture2D(lane, (pixel + 0.5) / uSize);
  }
  $copy vec4 incomingAt(vec2 pixel) {
    return uIncomingFirst > 0.5 ? texel(uFirst, pixel) : texel(uSecond, pixel);
  }
  $copy vec4 outgoingAt(vec2 pixel) {
    return uIncomingFirst > 0.5 ? texel(uSecond, pixel) : texel(uFirst, pixel);
  }
  float codeOf(float from, float to) {
    vec2 at = (floor(vec2(to, from) * 255.0 + 0.5) + 0.5) / ${EIGHT_BIT_CODES}.0;
    return texture2D(uCodes, at).r;
  }
  vec2 pixelAt(float d, vec2 pixel) {
    float along = clamp(uReversed > 0.5 ? uExtent - 1.0 - d : d, 0.0, uExtent - 1.0) + uOrigin;
    return uVertical > 0.5 ? vec2(pixel.x, uSize.y - 1.0 - along) : vec2(along, pixel.y);
  }
  void main() {
    vec2 pixel = floor(vTexSamplingCoord * uSize);
    if (uMode < 0.5) {
      gl_FragColor = uShowFirst > 0.5 ? texel(uFirst, pixel) : texel(uSecond, pixel);
      return;
    }
    if (uMode < 1.5) {
      $copy vec4 from = outgoingAt(pixel);
      $copy vec4 to = incomingAt(pixel);
      float alpha = uKeepsAlpha > 0.5 ? from.a + (to.a - from.a) * uProgress : 1.0;
      vec3 shownFrom = uKeepsAlpha > 0.5 && from.a <= 0.0 ? to.rgb : from.rgb;
      vec3 shownTo = uKeepsAlpha > 0.5 && to.a <= 0.0 ? from.rgb : to.rgb;
      if (uByCodes > 0.5) {
        gl_FragColor =
          vec4(codeOf(shownFrom.r, shownTo.r), codeOf(shownFrom.g, shownTo.g), codeOf(shownFrom.b, shownTo.b), alpha);
      } else {
        gl_FragColor = vec4(flushedLight(mixInLight(shownFrom, shownTo, uProgress)), alpha);
      }
      return;
    }
    float row = uSize.y - 1.0 - pixel.y;
    float along = (uVertical > 0.5 ? row : pixel.x) - uOrigin;
    float d = uReversed > 0.5 ? uExtent - 1.0 - along : along;
    if (d < uEdge) {
      float shift = uMode > 2.5 ? uExtent - uEdge : 0.0;
      gl_FragColor = incomingAt(pixelAt(d + shift, pixel));
    } else {
      float away = uMode > 3.5 ? uEdge : 0.0;
      gl_FragColor = outgoingAt(pixelAt(d - away, pixel));
    }
  }
  """.trimIndent()
