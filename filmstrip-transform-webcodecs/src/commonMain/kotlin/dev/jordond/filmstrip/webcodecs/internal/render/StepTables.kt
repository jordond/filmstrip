@file:OptIn(ExperimentalWasmJsInterop::class)

package dev.jordond.filmstrip.webcodecs.internal.render

import dev.jordond.filmstrip.effect.WebGlTable
import dev.jordond.filmstrip.webcodecs.internal.BrowserExportFailure
import dev.jordond.filmstrip.webcodecs.internal.interop.WebGl2
import dev.jordond.filmstrip.webcodecs.internal.interop.toUint8Array
import kotlin.js.ExperimentalWasmJsInterop
import kotlin.js.JsAny

internal class StepTables(
  private val gl: WebGl2,
  private val maxTextureSide: Int = gl.getParameter(GL_MAX_TEXTURE_SIZE),
  private val maxResidentBytes: Long = MAX_RESIDENT_TABLE_BYTES,
) {
  private val residents = mutableListOf<Resident>()
  private var residentBytes = 0L

  val textures: List<JsAny> get() = residents.map { it.texture }

  fun textureOf(
    reader: String,
    table: WebGlTable,
  ): JsAny {
    val resident = residentOf(table) ?: upload(reader, table)
    if (residents.lastOrNull() !== resident) {
      residents.remove(resident)
      residents.add(resident)
    }
    return resident.texture
  }

  fun evictPastBound() {
    while (residentBytes > maxResidentBytes && residents.size > 1) {
      val oldest = residents.removeAt(0)
      gl.deleteTexture(oldest.texture)
      residentBytes -= oldest.bytes
    }
  }

  fun forget() {
    residents.forEach { gl.deleteTexture(it.texture) }
    residents.clear()
    residentBytes = 0L
  }

  private fun residentOf(table: WebGlTable): Resident? =
    residents.firstOrNull { resident -> resident.instances.any { it === table } }
      ?: residents.firstOrNull { it.instances.first() == table }?.also { it.instances += table }

  private fun upload(
    reader: String,
    table: WebGlTable,
  ): Resident {
    if (table.width > maxTextureSide || table.height > maxTextureSide) {
      throw BrowserExportFailure(
        "$reader needs a ${table.width}x${table.height} texture, and this GL context's MAX_TEXTURE_SIZE is " +
          "$maxTextureSide.",
      )
    }
    val texture = createTexture(gl, GL_NEAREST)
    gl.pixelStorei(GL_UNPACK_FLIP_Y_WEBGL, 0)
    gl.texImage2D(
      GL_TEXTURE_2D,
      0,
      GL_RGBA,
      table.width,
      table.height,
      0,
      GL_RGBA,
      GL_UNSIGNED_BYTE,
      table.bytes.toUint8Array(),
    )
    return Resident(texture, table.bytes.size, mutableListOf(table)).also {
      residents.add(it)
      residentBytes += it.bytes
    }
  }

  private class Resident(
    val texture: JsAny,
    val bytes: Int,
    val instances: MutableList<WebGlTable>,
  )
}

private const val MAX_RESIDENT_TABLE_BYTES = 128L * 1024 * 1024
