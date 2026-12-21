@file:OptIn(ExperimentalWasmJsInterop::class)

package dev.jordond.filmstrip.webcodecs.internal.render

import dev.jordond.filmstrip.webcodecs.internal.RenderedClip
import dev.jordond.filmstrip.webcodecs.internal.interop.WebGl2
import kotlin.js.ExperimentalWasmJsInterop
import kotlin.js.JsAny

internal class StillTextures(
  private val gl: WebGl2,
) {
  private val textures = LinkedHashMap<RenderedClip, JsAny>()

  var peak: Int = 0
    private set

  fun textureOf(
    clip: RenderedClip,
    upload: (JsAny) -> Unit,
  ): JsAny {
    textures.remove(clip)?.let {
      textures[clip] = it
      return it
    }
    val target = createTexture(gl, GL_LINEAR)
    upload(target)
    textures[clip] = target
    peak = maxOf(peak, textures.size)
    if (textures.size > LIMIT) {
      val oldest = textures.keys.first()
      textures.remove(oldest)?.let { gl.deleteTexture(it) }
    }
    return target
  }

  fun forget(clip: RenderedClip) {
    textures.remove(clip)?.let { gl.deleteTexture(it) }
  }

  fun forgetAll() {
    textures.values.forEach { gl.deleteTexture(it) }
    textures.clear()
  }

  private companion object {
    const val LIMIT = 8
  }
}
