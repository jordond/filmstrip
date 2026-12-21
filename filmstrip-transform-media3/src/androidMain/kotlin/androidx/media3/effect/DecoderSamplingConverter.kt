package androidx.media3.effect

import android.content.Context
import android.hardware.HardwareBuffer
import android.opengl.GLES11Ext
import android.opengl.GLES20
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.ColorInfo
import androidx.media3.common.GlTextureInfo
import androidx.media3.common.VideoFrameProcessingException
import androidx.media3.common.util.ExperimentalApi
import androidx.media3.common.util.GlUtil
import androidx.media3.common.video.Frame
import androidx.media3.common.video.FrameProcessor
import androidx.media3.common.video.HardwareBufferFrame
import java.util.concurrent.Executor
import java.util.function.Consumer

@OptIn(markerClass = [ExperimentalApi::class])
internal fun decoderSampledFrameProcessors(
  context: Context,
  workingColorSpace: ColorInfo?,
): FrameProcessor.Factory = processorsCompositingWith(context, workingColorSpace, laneCompositors)

@OptIn(markerClass = [ExperimentalApi::class])
internal fun itemDrainedFrameProcessors(
  context: Context,
  workingColorSpace: ColorInfo?,
): FrameProcessor.Factory =
  FrameProcessor.Factory { output, listenerExecutor, listener ->
    val drain = ItemSwitchDrain(listenerExecutor, listener)
    drain.gate(
      processorsCompositingWith(context, workingColorSpace, drain.compositors(laneCompositors))
        .create(output, listenerExecutor, listener),
    )
  }

@OptIn(markerClass = [ExperimentalApi::class])
private fun processorsCompositingWith(
  context: Context,
  workingColorSpace: ColorInfo?,
  compositors: GlTextureFrameCompositor.Factory,
): FrameProcessor.Factory =
  DefaultGlFrameProcessor.Factory
    .Builder(context)
    .apply { workingColorSpace?.let(::setWorkingColorSpace) }
    .setFrameToGlTextureConverterFactory { working, errors ->
      DecoderSamplingConverter(context.applicationContext, working, errors)
    }.setGlTextureFrameCompositorFactory(compositors)
    .build()

@OptIn(markerClass = [ExperimentalApi::class])
internal class DecoderSamplingConverter(
  private val context: Context,
  private val workingColorSpace: ColorInfo,
  errors: Consumer<VideoFrameProcessingException>,
) : FrameToGlTextureConverter {
  private val jni: HardwareBufferJniWrapper = HardwareBufferJni.INSTANCE
  private val media3 = DefaultFrameToGlTextureConverter(context, jni, workingColorSpace, errors)
  private val samplers = HashMap<ColorInfo, DefaultShaderProgram>()
  private val drawn = HashMap<HardwareBufferFrame, FrameProcessorUtils.EglImageTextureWrapper>()
  private val framebuffer = IntArray(1)
  private var closed = false

  override fun convert(
    frame: Frame,
    glExecutor: Executor,
    listenerExecutor: Executor,
    listener: FrameProcessor.Listener,
  ): GlTextureFrame? {
    if (closed) return null
    val decoded = frame as? HardwareBufferFrame
    val buffer = decoded?.hardwareBuffer
    if (decoded == null || buffer == null || buffer.format in RGB_BUFFERS) {
      return media3.convert(frame, glExecutor, listenerExecutor, listener)
    }
    return sampled(decoded, buffer, glExecutor, listenerExecutor, listener)
  }

  private fun sampled(
    frame: HardwareBufferFrame,
    buffer: HardwareBuffer,
    glExecutor: Executor,
    listenerExecutor: Executor,
    listener: FrameProcessor.Listener,
  ): GlTextureFrame {
    val format = frame.format
    val inputColor = format.colorInfo ?: ColorInfo.SDR_BT709_LIMITED
    val turned = format.rotationDegrees % HALF_TURN != 0
    val width = if (turned) format.height else format.width
    val height = if (turned) format.width else format.height
    var image: FrameProcessorUtils.EglImageTextureWrapper? = null
    var output = C.INDEX_UNSET

    try {
      image =
        FrameProcessorUtils.createAndBindEglImage(
          GlUtil.getDefaultEglDisplay(),
          buffer,
          jni,
          GLES11Ext.GL_TEXTURE_EXTERNAL_OES,
          false,
        )
      output = GlUtil.createTexture(width, height, holdsHighPrecision(inputColor))
      val matrix = FloatArray(MATRIX_SIZE)
      MatrixUtils.populateTransformationMatrix(
        matrix,
        buffer.width,
        buffer.height,
        width,
        height,
        format.rotationDegrees,
      )
      draw(
        image.texId,
        output,
        width,
        height,
        matrix,
        inputColor,
        frame.contentTimeUs,
      )
      drawn[frame] = image.withOutputTexId(output)
    } catch (failure: GlUtil.GlException) {
      throw released(failure, image, output)
    } catch (failure: VideoFrameProcessingException) {
      throw released(failure, image, output)
    }

    return GlTextureFrame
      .Builder(GlTextureInfo(output, C.INDEX_UNSET, C.INDEX_UNSET, width, height), glExecutor) {
        val held = drawn.remove(frame) ?: return@Builder
        FrameProcessorUtils.releaseEglImageTexture(held, jni)
        val fence = GlUtil.createSyncFences(1).firstOrNull()
        if (fence == null) GLES20.glFinish()
        listenerExecutor.execute { listener.onFrameProcessed(frame, fence) }
      }.setPresentationTimeUs(frame.contentTimeUs)
      .setFormat(
        format
          .buildUpon()
          .setWidth(width)
          .setHeight(height)
          .setColorInfo(workingColorSpace)
          .setRotationDegrees(0)
          .build(),
      ).setMetadata(frame.metadata)
      .build()
  }

  private fun draw(
    input: Int,
    output: Int,
    width: Int,
    height: Int,
    matrix: FloatArray,
    inputColor: ColorInfo,
    presentationTimeUs: Long,
  ) {
    val sampler = samplerFor(inputColor)
    val previous = IntArray(1)
    GLES20.glGetIntegerv(GLES20.GL_FRAMEBUFFER_BINDING, previous, 0)
    if (framebuffer[0] == 0) GLES20.glGenFramebuffers(1, framebuffer, 0)
    GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, framebuffer[0])
    GLES20.glFramebufferTexture2D(GLES20.GL_FRAMEBUFFER, GLES20.GL_COLOR_ATTACHMENT0, GLES20.GL_TEXTURE_2D, output, 0)
    GLES20.glViewport(0, 0, width, height)
    GLES20.glDisable(GLES20.GL_BLEND)
    GlUtil.clearFocusedBuffers()
    sampler.configure(width, height)
    sampler.setTextureTransformMatrix(matrix)
    sampler.drawFrame(input, presentationTimeUs)
    GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, previous[0])
    GlUtil.checkGlError()
  }

  private fun samplerFor(inputColor: ColorInfo): DefaultShaderProgram =
    samplers.getOrPut(inputColor) {
      DefaultShaderProgram.createWithExternalSampler(
        context,
        inputColor,
        samplerOutputColor(),
        DefaultVideoFrameProcessor.WORKING_COLOR_SPACE_DEFAULT,
        true,
      )
    }

  private fun holdsHighPrecision(inputColor: ColorInfo): Boolean =
    FrameProcessorUtils.useHighPrecisionColorComponents(workingColorSpace) || ColorInfo.isTransferHdr(inputColor)

  private fun samplerOutputColor(): ColorInfo =
    if (ColorInfo.isWideColorGamut(workingColorSpace)) {
      workingColorSpace.buildUpon().setColorTransfer(C.COLOR_TRANSFER_LINEAR).build()
    } else {
      ColorInfo.SDR_BT709_LIMITED
    }

  private fun released(
    failure: Exception,
    image: FrameProcessorUtils.EglImageTextureWrapper?,
    output: Int,
  ): VideoFrameProcessingException {
    val raised = VideoFrameProcessingException.from(failure)
    try {
      image?.let { FrameProcessorUtils.releaseEglImageTexture(it, jni) }
      if (output != C.INDEX_UNSET) GlUtil.deleteTexture(output)
    } catch (cleanup: GlUtil.GlException) {
      raised.addSuppressed(cleanup)
    }
    return raised
  }

  override fun close() {
    if (closed) return
    closed = true
    try {
      samplers.values.forEach(DefaultShaderProgram::release)
      drawn.values.forEach { FrameProcessorUtils.releaseEglImageTexture(it, jni) }
      if (framebuffer[0] != 0) GLES20.glDeleteFramebuffers(1, framebuffer, 0)
    } catch (failure: GlUtil.GlException) {
      throw VideoFrameProcessingException.from(failure)
    } finally {
      samplers.clear()
      drawn.clear()
      media3.close()
    }
  }

  private companion object {
    const val HALF_TURN = 180
    const val MATRIX_SIZE = 16
    val RGB_BUFFERS = setOf(HardwareBuffer.RGBA_8888, HardwareBuffer.RGBA_FP16, HardwareBuffer.RGBA_1010102)
  }
}
