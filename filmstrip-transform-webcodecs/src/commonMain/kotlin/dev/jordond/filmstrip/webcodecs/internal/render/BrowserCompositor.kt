@file:OptIn(ExperimentalWasmJsInterop::class)

package dev.jordond.filmstrip.webcodecs.internal.render

import dev.jordond.filmstrip.effect.WebGlOverlay
import dev.jordond.filmstrip.effect.WebGlPass
import dev.jordond.filmstrip.geometry.Fill
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.HdrTransfer
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.picture.PictureOrientation
import dev.jordond.filmstrip.transform.internal.geometry.PixelRect
import dev.jordond.filmstrip.webcodecs.internal.BrowserRender
import dev.jordond.filmstrip.webcodecs.internal.ClipPassStage
import dev.jordond.filmstrip.webcodecs.internal.MICROS_PER_SECOND
import dev.jordond.filmstrip.webcodecs.internal.RenderedClip
import dev.jordond.filmstrip.webcodecs.internal.RenderedLayer
import dev.jordond.filmstrip.webcodecs.internal.TEN_BIT_FORMAT
import dev.jordond.filmstrip.webcodecs.internal.interop.JsOptions
import dev.jordond.filmstrip.webcodecs.internal.interop.OffscreenCanvas
import dev.jordond.filmstrip.webcodecs.internal.interop.VideoSample
import dev.jordond.filmstrip.webcodecs.internal.interop.WebGl2
import dev.jordond.filmstrip.webcodecs.internal.interop.asString
import dev.jordond.filmstrip.webcodecs.internal.interop.toFloat32Array
import kotlin.js.ExperimentalWasmJsInterop
import kotlin.js.JsAny
import kotlin.time.Duration
import kotlin.time.Duration.Companion.microseconds

internal class TransitionSide(
  val clip: RenderedClip,
  val frame: VideoSample,
)

internal class LayerSide(
  val layer: RenderedLayer,
  val clip: RenderedClip,
  val frame: VideoSample,
)

internal class BrowserCompositor(
  private val canvas: OffscreenCanvas,
  private val gl: WebGl2,
  private val width: Int,
  private val height: Int,
  private val program: JsAny,
  private val buffer: JsAny,
  private val texture: JsAny?,
  private val texMatrix: JsAny?,
  private val quadScale: JsAny?,
  private val quadOffset: JsAny?,
  private val opacity: JsAny?,
  private val colorMatrix: JsAny?,
  private val compositionColorMatrix: JsAny?,
  private val levelUniforms: ClipLevelUniforms,
  private val blur: BlurPass?,
  private val hdr: HdrPass?,
  private val hdrTransfer: HdrTransfer?,
  private val clearColor: FloatArray,
) {
  private var current: RenderedClip? = null
  private var overlayPass: BrowserOverlayPass? = null
  private var toneMapPass: ToneMapPass? = null
  private val shaderPass = ShaderPass(gl, buffer, width, height, hdrTransfer != null)
  private val clipFrames = PassFrames(gl, hdrTransfer != null, FrameAlpha.Straight)
  private val compositionFrames = PassFrames(gl, hdrTransfer != null, FrameAlpha.Straight)
  private var underFillStage: UnderFillStage? = null
  private var transitionPass: TransitionPass? = null
  private var sdPrimariesPass: SdPrimariesPass? = null
  private var uprightPass: UprightPass? = null
  private val stillTextures = LinkedHashMap<RenderedClip, JsAny>()

  var peakStillTextures: Int = 0
    private set

  var compositionUs: Double = 0.0
    private set

  fun clip(clip: RenderedClip) {
    current = clip
    uploadClip(clip)
  }

  private fun uploadClip(clip: RenderedClip) {
    gl.useProgram(program)
    if (!clip.matrix.varies) gl.uniformMatrix3fv(texMatrix, false, clip.matrix.at(Duration.ZERO).toFloat32Array())
    gl.uniform2f(quadScale, clip.quadHalfW, clip.quadHalfH)
    gl.uniform2f(quadOffset, clip.quadOffsetX, clip.quadOffsetY)
    gl.uniformMatrix4fv(colorMatrix, false, clip.colorMatrix.toFloat32Array())
    gl.uniformMatrix4fv(compositionColorMatrix, false, clip.compositionColorMatrix.toFloat32Array())
    levelUniforms.upload(gl, clip.levels, clip.cornersTested)
  }

  suspend fun draw(
    frame: VideoSample,
    compositionUs: Double,
    compositionOverlays: List<WebGlOverlay>,
    compositionPasses: List<WebGlPass>,
    compositionPassesOverOverlays: List<WebGlPass>,
    partner: TransitionSide? = null,
    layers: List<LayerSide> = emptyList(),
    layerUs: Double = compositionUs,
  ) {
    this.compositionUs = compositionUs
    val clip = checkNotNull(current) { "clip() must run before draw()" }
    val mix = clip.transitionMixAt(compositionUs)
    val finished = targetFor(compositionPasses, compositionPassesOverOverlays)
    if (mix == null) {
      layClip(clip, frame, compositionUs, finished)
    } else {
      val pass = transition()
      if (mix.color != null) {
        layClip(clip, frame, compositionUs, pass.frame(width, height))
        pass.mix(mix, finished, width, height)
      } else {
        val other = checkNotNull(partner) { "A transition between two clips needs the other side's frame." }
        val firstFrame = pass.frame(width, height)
        val secondFrame = pass.secondFrame(width, height)
        uploadClip(other.clip)
        layClip(other.clip, other.frame, compositionUs, if (mix.partnerIsLater) secondFrame else firstFrame)
        uploadClip(clip)
        layClip(clip, frame, compositionUs, if (mix.partnerIsLater) firstFrame else secondFrame)
        pass.mixSides(mix, finished, width, height)
      }
    }
    layLayers(layers, layerUs, finished)
    finishComposition(compositionPasses, compositionOverlays, compositionPassesOverOverlays, compositionUs)
  }

  private suspend fun layClip(
    clip: RenderedClip,
    frame: VideoSample,
    compositionUs: Double,
    target: JsAny?,
  ) {
    drawOverFill(clip, pictureOf(clip, frame, compositionUs), target, compositionUs)
  }

  private suspend fun layLayers(
    layers: List<LayerSide>,
    compositionUs: Double,
    target: JsAny?,
  ) {
    if (layers.isEmpty()) return
    for (side in layers) {
      val clip = side.clip
      uploadClip(clip)
      val source = pictureOf(clip, side.frame, compositionUs)
      val scissor = side.layer.scissor
      if (clip.passesUnderFill.isEmpty()) {
        gl.bindFramebuffer(GL_FRAMEBUFFER, target)
        gl.useProgram(program)
        gl.uniform1f(opacity, side.layer.weight)
        scissored(scissor) { drawPicture(clip, source, compositionUs) }
        gl.uniform1f(opacity, 1f)
      } else {
        val stage = underFill()
        stage.open(width, height, clearColor)
        scissored(scissor) { drawPicture(clip, source, compositionUs) }
        val picture = stage.run(shaderPass, clip.passesUnderFill, width, height, compositionUs.microseconds)
        gl.bindFramebuffer(GL_FRAMEBUFFER, target)
        stage.lay(picture, side.layer.weight)
      }
    }
    current?.let(::uploadClip)
  }

  private fun scissored(
    rect: PixelRect,
    draw: () -> Unit,
  ) {
    gl.enable(GL_SCISSOR_TEST)
    gl.scissor(rect.left, height - rect.bottom, rect.width, rect.height)
    try {
      draw()
    } finally {
      gl.disable(GL_SCISSOR_TEST)
    }
  }

  private suspend fun pictureOf(
    clip: RenderedClip,
    frame: VideoSample,
    compositionUs: Double,
  ): JsAny {
    val toneMapFrom = clip.toneMapFrom
    val solid = clip.source as? MediaSource.Solid
    val decoded =
      when {
        hdr != null && solid != null -> hdr.solid(gl, solid, program, clearColor)
        hdr != null -> hdr.unpack(gl, frame, program)
        toneMapFrom != null -> toneMap().toneMap(gl, frame, toneMapFrom, program)
        solid == null && clip.source is MediaSource.Image -> stillTexture(clip, frame)
        else -> uploadImage(frame)
      }
    val upright = uprightOf(clip.orientation, frame, decoded)
    val source = clip.passStage?.let { drawClipStage(clip, it, upright, compositionUs) } ?: upright
    if (clip.matrix.varies) {
      gl.useProgram(program)
      gl.uniformMatrix3fv(texMatrix, false, clip.matrix.at(compositionUs.microseconds).toFloat32Array())
    }
    if (clip.levels.any { it.matrix.varies }) {
      gl.useProgram(program)
      levelUniforms.uploadAt(gl, clip.levels, compositionUs.microseconds)
    }
    return source
  }

  private fun drawOverFill(
    clip: RenderedClip,
    source: JsAny,
    target: JsAny?,
    compositionUs: Double,
  ) {
    if (clip.passesUnderFill.isEmpty()) {
      drawFillUnder(clip, source, target, compositionUs)
      drawPicture(clip, source, compositionUs)
    } else {
      val stage = underFill()
      if (blur != null && clip.hasBars) {
        drawFillUnder(clip, source, stage.frame(width, height), compositionUs)
      } else {
        stage.open(width, height, clearColor)
      }
      drawPicture(clip, source, compositionUs)
      val picture = stage.run(shaderPass, clip.passesUnderFill, width, height, compositionUs.microseconds)
      gl.bindFramebuffer(GL_FRAMEBUFFER, target)
      gl.clear(GL_COLOR_BUFFER_BIT)
      stage.lay(picture)
    }
  }

  private fun drawFillUnder(
    clip: RenderedClip,
    source: JsAny,
    target: JsAny?,
    compositionUs: Double,
  ) {
    if (blur != null && clip.hasBars) {
      drawBackground(blur, clip, source, target, compositionUs)
      gl.useProgram(program)
      gl.uniform2f(quadScale, clip.quadHalfW, clip.quadHalfH)
    } else {
      gl.bindFramebuffer(GL_FRAMEBUFFER, target)
      gl.clear(GL_COLOR_BUFFER_BIT)
    }
  }

  private fun drawPicture(
    clip: RenderedClip,
    source: JsAny,
    compositionUs: Double,
  ) {
    gl.useProgram(program)
    gl.activeTexture(GL_TEXTURE0)
    gl.bindTexture(GL_TEXTURE_2D, source)
    gl.drawArrays(GL_TRIANGLE_STRIP, 0, QUAD_VERTICES)
    drawClipOverlays(clip, clip.quadHalfW, clip.quadHalfH, compositionUs)
  }

  suspend fun drawFill(
    compositionUs: Double,
    compositionOverlays: List<WebGlOverlay>,
    compositionPasses: List<WebGlPass>,
    compositionPassesOverOverlays: List<WebGlPass>,
    layers: List<LayerSide> = emptyList(),
  ) {
    this.compositionUs = compositionUs
    val finished = targetFor(compositionPasses, compositionPassesOverOverlays)
    gl.bindFramebuffer(GL_FRAMEBUFFER, finished)
    gl.clear(GL_COLOR_BUFFER_BIT)
    layLayers(layers, compositionUs, finished)
    finishComposition(compositionPasses, compositionOverlays, compositionPassesOverOverlays, compositionUs)
  }

  private fun targetFor(
    compositionPasses: List<WebGlPass>,
    compositionPassesOverOverlays: List<WebGlPass>,
  ): JsAny? =
    if (compositionPasses.isEmpty() && compositionPassesOverOverlays.isEmpty()) {
      hdr?.outputFbo
    } else {
      compositionFrames.read(width, height).framebuffer
    }

  private fun finishComposition(
    compositionPasses: List<WebGlPass>,
    compositionOverlays: List<WebGlOverlay>,
    compositionPassesOverOverlays: List<WebGlPass>,
    compositionUs: Double,
  ) {
    val time = compositionUs.microseconds
    val output = hdr?.outputFbo
    if (compositionPassesOverOverlays.isEmpty()) {
      if (compositionPasses.isNotEmpty()) {
        shaderPass.runOnto(compositionPasses, compositionFrames, output, width, height, time)
      }
      drawCompositionOverlays(compositionOverlays, compositionUs)
    } else {
      shaderPass.run(compositionPasses, compositionFrames, width, height, time)
      shaderPass.drawPremultiplied(compositionFrames, width, height) {
        drawCompositionOverlays(compositionOverlays, compositionUs)
      }
      shaderPass.runOnto(compositionPassesOverOverlays, compositionFrames, output, width, height, time)
    }
    gl.useProgram(program)
  }

  private fun drawClipStage(
    clip: RenderedClip,
    stage: ClipPassStage,
    decoded: JsAny,
    compositionUs: Double,
  ): JsAny {
    val time = compositionUs.microseconds
    gl.useProgram(program)
    gl.uniformMatrix3fv(texMatrix, false, stage.matrix.at(time).toFloat32Array())
    gl.uniform2f(quadScale, 1f, 1f)
    gl.uniform2f(quadOffset, 0f, 0f)
    gl.uniformMatrix4fv(colorMatrix, false, stage.colorMatrix.toFloat32Array())
    gl.uniformMatrix4fv(compositionColorMatrix, false, IDENTITY_4.toFloat32Array())
    levelUniforms.upload(gl, stage.levels, stage.cornersTested)
    levelUniforms.uploadAt(gl, stage.levels, time)

    gl.bindFramebuffer(GL_FRAMEBUFFER, clipFrames.read(stage.width, stage.height).framebuffer)
    gl.viewport(0, 0, stage.width, stage.height)
    gl.clearColor(0f, 0f, 0f, 0f)
    gl.clear(GL_COLOR_BUFFER_BIT)
    gl.clearColor(clearColor[0], clearColor[1], clearColor[2], 1f)
    gl.disable(GL_BLEND)
    gl.activeTexture(GL_TEXTURE0)
    gl.bindTexture(GL_TEXTURE_2D, decoded)
    gl.drawArrays(GL_TRIANGLE_STRIP, 0, QUAD_VERTICES)
    gl.enable(GL_BLEND)
    gl.viewport(0, 0, width, height)

    var result = shaderPass.run(stage.passes, clipFrames, stage.width, stage.height, time)
    if (stage.overlays.isNotEmpty()) {
      shaderPass.drawPremultiplied(clipFrames, stage.width, stage.height) {
        overlays().draw(stage.overlays, compositionUs, stage.overlayMatrix.at(time), 1f, 1f, IDENTITY_4)
      }
      result = shaderPass.run(stage.passesOverOverlays, clipFrames, stage.width, stage.height, time)
    }
    uploadClip(clip)
    return result
  }

  val tableTextures: List<JsAny> get() = shaderPass.tableTextures

  fun forgetStill(clip: RenderedClip) {
    stillTextures.remove(clip)?.let { gl.deleteTexture(it) }
  }

  fun forgetUploads() {
    forgetStills()
    overlayPass?.forget()
    shaderPass.forgetTables()
  }

  private fun drawClipOverlays(
    clip: RenderedClip,
    halfWidth: Float,
    halfHeight: Float,
    compositionUs: Double,
  ) {
    if (clip.overlays.isEmpty()) return
    overlays().draw(
      clip.overlays,
      compositionUs,
      clip.overlayMatrix.at(compositionUs.microseconds),
      halfWidth,
      halfHeight,
      clip.compositionColorMatrix,
    )
  }

  private fun drawCompositionOverlays(
    overlays: List<WebGlOverlay>,
    compositionUs: Double,
  ) {
    if (overlays.isEmpty()) return
    overlays().draw(overlays, compositionUs, IDENTITY_3, 1f, 1f, IDENTITY_4)
  }

  private fun overlays(): BrowserOverlayPass =
    overlayPass ?: BrowserOverlayPass.create(gl, buffer, hdrTransfer).also { overlayPass = it }

  private fun underFill(): UnderFillStage =
    underFillStage ?: UnderFillStage.create(gl, buffer, hdrTransfer != null).also { underFillStage = it }

  private fun transition(): TransitionPass =
    transitionPass ?: TransitionPass.create(gl, buffer, hdrTransfer != null).also { transitionPass = it }

  private fun toneMap(): ToneMapPass =
    toneMapPass ?: buildToneMapPass(gl, width, height, buffer).also { toneMapPass = it }

  private fun forgetStills() {
    stillTextures.values.forEach { gl.deleteTexture(it) }
    stillTextures.clear()
  }

  private fun stillTexture(
    clip: RenderedClip,
    frame: VideoSample,
  ): JsAny {
    stillTextures.remove(clip)?.let {
      stillTextures[clip] = it
      return it
    }
    val target = createTexture(gl, GL_LINEAR)
    uploadInto(target, frame)
    stillTextures[clip] = target
    peakStillTextures = maxOf(peakStillTextures, stillTextures.size)
    if (stillTextures.size > STILL_TEXTURES) {
      val oldest = stillTextures.keys.first()
      stillTextures.remove(oldest)?.let { gl.deleteTexture(it) }
    }
    return target
  }

  private fun uploadImage(frame: VideoSample): JsAny {
    val target = checkNotNull(texture) { "an SDR compositor always has an upload texture" }
    return uploadInto(target, frame)
  }

  private fun uploadInto(
    target: JsAny,
    frame: VideoSample,
  ): JsAny {
    gl.activeTexture(GL_TEXTURE0)
    gl.bindTexture(GL_TEXTURE_2D, target)
    gl.pixelStorei(GL_UNPACK_FLIP_Y_WEBGL, 1)
    val image = frame.toVideoFrame()
    val primaries = sdPrimariesCodePoint(image.colorSpace.primaries?.asString())
    if (primaries != null) gl.pixelStorei(GL_UNPACK_COLORSPACE_CONVERSION_WEBGL, GL_NONE)
    try {
      gl.texImage2D(GL_TEXTURE_2D, 0, GL_RGBA, GL_RGBA, GL_UNSIGNED_BYTE, image)
    } finally {
      gl.pixelStorei(GL_UNPACK_COLORSPACE_CONVERSION_WEBGL, GL_BROWSER_DEFAULT_WEBGL)
      image.close()
    }
    return primaries?.let { sdPrimaries().moved(gl, target, frame.codedWidth, frame.codedHeight, it, program) }
      ?: target
  }

  private fun uprightOf(
    orientation: PictureOrientation,
    frame: VideoSample,
    decoded: JsAny,
  ): JsAny {
    if (orientation == PictureOrientation.Normal) return decoded
    val pass = uprightPass ?: UprightPass.create(gl, buffer).also { uprightPass = it }
    val turned = pass.upright(decoded, Size(frame.codedWidth, frame.codedHeight), orientation, hdr != null)
    gl.viewport(0, 0, width, height)
    gl.useProgram(program)
    return turned
  }

  private fun sdPrimaries(): SdPrimariesPass =
    sdPrimariesPass ?: buildSdPrimariesPass(gl, width, height, buffer).also { sdPrimariesPass = it }

  private fun drawBackground(
    blur: BlurPass,
    clip: RenderedClip,
    source: JsAny,
    target: JsAny?,
    compositionUs: Double,
  ) {
    gl.useProgram(program)
    gl.viewport(0, 0, width, height)
    gl.bindFramebuffer(GL_FRAMEBUFFER, blur.coverFbo)
    gl.clearColor(0f, 0f, 0f, 0f)
    gl.clear(GL_COLOR_BUFFER_BIT)
    gl.clearColor(clearColor[0], clearColor[1], clearColor[2], 1f)
    gl.activeTexture(GL_TEXTURE0)
    gl.bindTexture(GL_TEXTURE_2D, source)
    gl.uniform2f(quadScale, clip.coverHalfW, clip.coverHalfH)
    gl.drawArrays(GL_TRIANGLE_STRIP, 0, QUAD_VERTICES)
    drawClipOverlays(clip, clip.coverHalfW, clip.coverHalfH, compositionUs)
    blur.blurCoverOnto(gl, target, width, height)
  }

  fun snapshot(
    timestampUs: Double,
    durationUs: Double,
  ): VideoSample {
    val pass = hdr ?: return canvasSample(timestampUs, durationUs)
    return VideoSample(
      pass.pack(gl, program),
      JsOptions()
        .put("format", TEN_BIT_FORMAT)
        .put("codedWidth", width)
        .put("codedHeight", height)
        .put("layout", pass.layout)
        .put("colorSpace", pass.colorSpace)
        .put("timestamp", timestampUs / MICROS_PER_SECOND)
        .put("duration", durationUs / MICROS_PER_SECOND)
        .build(),
    )
  }

  fun tenBitCodes(): ShortArray? = hdr?.codes(gl, program)

  fun present(
    timestampUs: Double,
    durationUs: Double,
  ): VideoSample {
    hdr?.present(gl, program)
    return canvasSample(timestampUs, durationUs)
  }

  private fun canvasSample(
    timestampUs: Double,
    durationUs: Double,
  ): VideoSample =
    VideoSample(
      canvas,
      JsOptions()
        .put("timestamp", timestampUs / MICROS_PER_SECOND)
        .put("duration", durationUs / MICROS_PER_SECOND)
        .build(),
    )

  fun release() {
    overlayPass?.release()
    toneMapPass?.release(gl)
    shaderPass.release()
    clipFrames.release()
    compositionFrames.release()
    underFillStage?.release()
    transitionPass?.release()
    sdPrimariesPass?.release(gl)
    uprightPass?.release()
    forgetStills()
    hdr?.release(gl)
    blur?.release(gl)
    gl.deleteTexture(texture)
    gl.deleteBuffer(buffer)
    gl.deleteProgram(program)
    gl.getExtension(LOSE_CONTEXT)?.loseContext()
  }

  companion object {
    fun create(
      width: Int,
      height: Int,
      fill: Fill,
      hdrTransfer: HdrTransfer? = null,
    ): BrowserCompositor = compositorOf(width, height, fill, hdrTransfer)
  }
}

private val IDENTITY_3 = floatArrayOf(1f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 1f)
private val IDENTITY_4 = floatArrayOf(1f, 0f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 0f, 1f)

private const val STILL_TEXTURES = 8
private const val LOSE_CONTEXT = "WEBGL_lose_context"
