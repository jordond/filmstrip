package dev.jordond.filmstrip.media3.internal.route

import android.content.Context
import android.opengl.GLES20
import android.opengl.GLES30
import androidx.media3.common.GlObjectsProvider
import androidx.media3.common.GlTextureInfo
import androidx.media3.common.VideoFrameProcessingException
import androidx.media3.common.util.GlUtil
import androidx.media3.common.util.Size
import androidx.media3.effect.BaseGlShaderProgram
import androidx.media3.effect.GlEffect
import androidx.media3.effect.GlShaderProgram
import androidx.media3.effect.LaneMixDrawer
import androidx.media3.effect.LayerMixDrawer
import androidx.media3.effect.PassthroughShaderProgram
import dev.jordond.filmstrip.media.HdrTransfer
import java.nio.ByteBuffer
import java.nio.ByteOrder

internal class LanePicture {
  @Volatile
  var captured: Captured? = null

  class Captured(
    val pixels: ByteBuffer,
    val width: Int,
    val height: Int,
    val hdr: Boolean,
  )
}

internal class LaneCapture(
  private val picture: LanePicture,
) : GlEffect {
  override fun toGlShaderProgram(
    context: Context,
    useHdr: Boolean,
  ): GlShaderProgram = CaptureProgram(useHdr)

  private inner class CaptureProgram(
    private val hdr: Boolean,
  ) : PassthroughShaderProgram() {
    override fun queueInputFrame(
      glObjectsProvider: GlObjectsProvider,
      inputTexture: GlTextureInfo,
      presentationTimeUs: Long,
    ) {
      try {
        picture.captured = LanePicture.Captured(inputTexture.read(hdr), inputTexture.width, inputTexture.height, hdr)
      } catch (failure: GlUtil.GlException) {
        onError(failure)
        return
      }
      super.queueInputFrame(glObjectsProvider, inputTexture, presentationTimeUs)
    }
  }
}

internal class LaneMix(
  private val picture: LanePicture,
  private val drawAt: (width: Int, height: Int) -> LaneDraw,
) : GlEffect {
  override fun toGlShaderProgram(
    context: Context,
    useHdr: Boolean,
  ): GlShaderProgram = MixProgram(useHdr)

  private inner class MixProgram(
    private val hdr: Boolean,
  ) : BaseGlShaderProgram(hdr, 1) {
    private val drawer = LaneMixDrawer(hdr)
    private val lower = UploadedPicture()

    override fun configure(
      inputWidth: Int,
      inputHeight: Int,
    ): Size = Size(inputWidth, inputHeight)

    override fun drawFrame(
      inputTexId: Int,
      presentationTimeUs: Long,
    ) {
      val partner = picture.captured ?: throw VideoFrameProcessingException(NO_PARTNER)
      if (partner.hdr != hdr) throw VideoFrameProcessingException(PARTNER_RANGE)
      try {
        drawer.draw(
          inputTexId,
          lower.textureOf(partner),
          drawAt(partner.width, partner.height),
          partner.width,
          partner.height,
        )
      } catch (failure: GlUtil.GlException) {
        throw VideoFrameProcessingException.from(failure)
      }
    }

    override fun release() {
      super.release()
      drawer.release()
      lower.release()
    }
  }
}

internal class LayerMix(
  private val picture: LanePicture,
  val draw: LayerDraw,
  val transfer: HdrTransfer? = null,
) : GlEffect {
  override fun toGlShaderProgram(
    context: Context,
    useHdr: Boolean,
  ): GlShaderProgram = MixProgram(useHdr)

  private inner class MixProgram(
    private val hdr: Boolean,
  ) : BaseGlShaderProgram(hdr, 1) {
    private val drawer = LayerMixDrawer(hdr)
    private val layer = UploadedPicture()

    override fun configure(
      inputWidth: Int,
      inputHeight: Int,
    ): Size = Size(inputWidth, inputHeight)

    override fun drawFrame(
      inputTexId: Int,
      presentationTimeUs: Long,
    ) {
      val captured = picture.captured ?: throw VideoFrameProcessingException(NO_LAYER)
      if (captured.hdr != hdr) throw VideoFrameProcessingException(LAYER_RANGE)
      try {
        drawer.draw(
          inputTexId,
          layer.textureOf(captured),
          draw,
          captured.width,
          captured.height,
          transfer = transfer.takeIf { hdr },
        )
      } catch (failure: GlUtil.GlException) {
        throw VideoFrameProcessingException.from(failure)
      }
    }

    override fun release() {
      super.release()
      try {
        drawer.release()
      } catch (failure: GlUtil.GlException) {
        throw VideoFrameProcessingException.from(failure)
      } finally {
        layer.release()
      }
    }
  }
}

private class UploadedPicture {
  private val texture = IntArray(1)

  fun textureOf(captured: LanePicture.Captured): Int {
    if (texture[0] != 0) return texture[0]
    GLES20.glGenTextures(1, texture, 0)
    GlUtil.bindTexture(GLES20.GL_TEXTURE_2D, texture[0], GLES20.GL_NEAREST)
    GLES20.glPixelStorei(GLES20.GL_UNPACK_ALIGNMENT, 1)
    captured.pixels.position(0)
    GLES20.glTexImage2D(
      GLES20.GL_TEXTURE_2D,
      0,
      if (captured.hdr) GLES30.GL_RGBA16F else GLES20.GL_RGBA,
      captured.width,
      captured.height,
      0,
      GLES20.GL_RGBA,
      if (captured.hdr) GLES30.GL_HALF_FLOAT else GLES20.GL_UNSIGNED_BYTE,
      captured.pixels,
    )
    GlUtil.checkGlError()
    return texture[0]
  }

  fun release() {
    if (texture[0] == 0) return
    try {
      GlUtil.deleteTexture(texture[0])
    } catch (failure: GlUtil.GlException) {
      throw VideoFrameProcessingException.from(failure)
    } finally {
      texture[0] = 0
    }
  }
}

private fun GlTextureInfo.read(hdr: Boolean): ByteBuffer {
  val bytes = width * height * RGBA * if (hdr) Short.SIZE_BYTES else Byte.SIZE_BYTES
  val buffer = ByteBuffer.allocateDirect(bytes).order(ByteOrder.nativeOrder())
  GlUtil.focusFramebufferUsingCurrentContext(fboId, width, height)
  GLES20.glReadPixels(
    0,
    0,
    width,
    height,
    GLES20.GL_RGBA,
    if (hdr) GLES30.GL_HALF_FLOAT else GLES20.GL_UNSIGNED_BYTE,
    buffer,
  )
  GlUtil.checkGlError()
  return buffer
}

private const val RGBA = 4
private const val NO_PARTNER = "The other lane of the transition was not drawn before this one."
private const val NO_LAYER = "The layer was not drawn before the picture it is mixed over."
private const val LAYER_RANGE = "The layer and the picture beneath it were drawn in different dynamic ranges."
private const val PARTNER_RANGE = "The two lanes of the transition were drawn in different dynamic ranges."
