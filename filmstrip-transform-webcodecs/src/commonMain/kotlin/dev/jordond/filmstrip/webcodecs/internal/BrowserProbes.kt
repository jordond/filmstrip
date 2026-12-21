@file:OptIn(ExperimentalWasmJsInterop::class)

package dev.jordond.filmstrip.webcodecs.internal

import dev.jordond.filmstrip.transform.internal.probe.TextureSideProbe
import dev.jordond.filmstrip.webcodecs.internal.interop.JsOptions
import dev.jordond.filmstrip.webcodecs.internal.interop.OffscreenCanvas
import dev.jordond.filmstrip.webcodecs.internal.render.GL_COLOR_ATTACHMENT0
import dev.jordond.filmstrip.webcodecs.internal.render.GL_FRAMEBUFFER
import dev.jordond.filmstrip.webcodecs.internal.render.GL_FRAMEBUFFER_COMPLETE
import dev.jordond.filmstrip.webcodecs.internal.render.GL_HALF_FLOAT
import dev.jordond.filmstrip.webcodecs.internal.render.GL_MAX_TEXTURE_SIZE
import dev.jordond.filmstrip.webcodecs.internal.render.GL_RGBA
import dev.jordond.filmstrip.webcodecs.internal.render.GL_RGBA16F
import dev.jordond.filmstrip.webcodecs.internal.render.GL_TEXTURE_2D
import kotlin.js.ExperimentalWasmJsInterop

internal const val WEBGL2_MIN_TEXTURE_SIDE: Int = 2048

internal fun browserCanRenderFloat(): Boolean =
  runCatching {
    val gl =
      OffscreenCanvas(1, 1).getContext("webgl2", JsOptions().build()) ?: return false
    try {
      if (gl.getExtension(COLOR_BUFFER_FLOAT) == null) return false
      val texture = gl.createTexture() ?: return false
      gl.bindTexture(GL_TEXTURE_2D, texture)
      gl.texImage2D(GL_TEXTURE_2D, 0, GL_RGBA16F, 1, 1, 0, GL_RGBA, GL_HALF_FLOAT, null)
      val framebuffer = gl.createFramebuffer() ?: return false
      gl.bindFramebuffer(GL_FRAMEBUFFER, framebuffer)
      gl.framebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, texture, 0)
      gl.checkFramebufferStatus(GL_FRAMEBUFFER) == GL_FRAMEBUFFER_COMPLETE
    } finally {
      gl.getExtension(LOSE_CONTEXT)?.loseContext()
    }
  }.getOrDefault(false)

internal fun browserMaxTextureSide(): Int = pageTextureSide.side()

internal fun webGlTextureSideProbe(read: () -> Int? = ::readPageTextureSide): TextureSideProbe =
  TextureSideProbe(WEBGL2_MIN_TEXTURE_SIDE, read)

private val pageTextureSide = webGlTextureSideProbe()

private fun readPageTextureSide(): Int? =
  runCatching {
    val gl = OffscreenCanvas(1, 1).getContext("webgl2", JsOptions().build()) ?: return@runCatching null
    try {
      gl.getParameter(GL_MAX_TEXTURE_SIZE)
    } finally {
      gl.getExtension(LOSE_CONTEXT)?.loseContext()
    }
  }.getOrNull()

private const val COLOR_BUFFER_FLOAT = "EXT_color_buffer_float"
private const val LOSE_CONTEXT = "WEBGL_lose_context"
