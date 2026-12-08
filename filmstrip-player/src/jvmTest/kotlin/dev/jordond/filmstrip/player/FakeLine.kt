package dev.jordond.filmstrip.player

import java.lang.reflect.Proxy
import javax.sound.sampled.SourceDataLine

internal class FakeLine {
  @Volatile
  var room: Int = 0

  @Volatile
  var position: Long = 0

  @Volatile
  var written: Int = 0
    private set

  @Volatile
  var closed: Boolean = false
    private set

  val line: SourceDataLine =
    Proxy.newProxyInstance(
      SourceDataLine::class.java.classLoader,
      arrayOf(SourceDataLine::class.java),
    ) { _, method, args ->
      when (method.name) {
        "available" -> {
          room
        }
        "getLongFramePosition" -> {
          position
        }
        "write" -> {
          val count = args[2] as Int
          written += count
          room -= count
          count
        }
        "close" -> {
          closed = true
          null
        }
        else -> {
          if (method.returnType == Boolean::class.javaPrimitiveType) false else null
        }
      }
    } as SourceDataLine
}
