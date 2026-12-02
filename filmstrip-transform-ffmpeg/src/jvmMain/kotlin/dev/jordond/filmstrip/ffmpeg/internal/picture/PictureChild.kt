package dev.jordond.filmstrip.ffmpeg.internal.picture

import dev.jordond.filmstrip.effects.overlay.OverlayPictureRead
import dev.jordond.filmstrip.ffmpeg.internal.process.FRAME_EXIT_GRACE_MILLIS
import dev.jordond.filmstrip.ffmpeg.internal.process.FRAME_STOP_GRACE_MILLIS
import dev.jordond.filmstrip.ffmpeg.internal.process.StderrTail
import dev.jordond.filmstrip.ffmpeg.internal.process.probeExpiredReason
import dev.jordond.filmstrip.transform.internal.ProbeOperation
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.time.Duration.Companion.milliseconds

@Throws(InterruptedException::class)
internal fun <R : Any, T> ranToEnd(
  command: List<String>,
  deadline: Long,
  timeoutMillis: Long,
  stdin: ((OutputStream) -> Unit)? = null,
  collect: (InputStream) -> R?,
  parse: (R) -> T?,
): OverlayPictureRead<T> {
  val name = File(command.first()).name
  val process =
    try {
      ProcessBuilder(command).start()
    } catch (unstarted: IOException) {
      return OverlayPictureRead.Refused(unstarted.message.orEmpty())
    }

  val stdout = AtomicReference<R?>()
  val stderr = StderrTail()
  val drains =
    listOfNotNull(
      drained(process, "stdout") { process.inputStream.use { stdout.set(collect(it)) } },
      drained(process, "stderr") {
        process.errorReader().forEachLine { line -> synchronized(stderr) { stderr.accept(line) } }
      },
      stdin?.let { write -> drained(process, "stdin") { process.outputStream.buffered().use(write) } },
    )

  try {
    if (stdin == null) runCatching { process.outputStream.close() }
    if (!process.waitFor(deadline - System.nanoTime(), TimeUnit.NANOSECONDS)) {
      val stoppedAt = timeoutMillis.milliseconds
      return OverlayPictureRead.Expired(ProbeOperation.PICTURE_DECODE, stoppedAt, probeExpiredReason(name, stoppedAt))
    }
    drains.forEach { it.join(FRAME_EXIT_GRACE_MILLIS) }
    val read = stdout.get()?.takeIf { process.exitValue() == 0 }?.let(parse)
    return read?.let { OverlayPictureRead.Read(it) }
      ?: OverlayPictureRead.Refused(
        synchronized(stderr) { stderr.text() }.ifBlank { "$name read no picture out of it." },
      )
  } finally {
    settle(process, drains)
  }
}

private fun drained(
  process: Process,
  stream: String,
  drain: () -> Unit,
): Thread =
  Thread { runCatching(drain) }.apply {
    name = "filmstrip-ffmpeg-picture-$stream-${process.pid()}"
    isDaemon = true
    start()
  }

private fun settle(
  process: Process,
  drains: List<Thread>,
) {
  var interrupted = Thread.interrupted()

  fun waited(wait: () -> Boolean): Boolean =
    try {
      wait()
    } catch (
      @Suppress("SwallowedException") again: InterruptedException,
    ) {
      interrupted = true
      false
    }

  try {
    if (process.isAlive) {
      process.destroy()
      if (!waited { process.waitFor(FRAME_STOP_GRACE_MILLIS, TimeUnit.MILLISECONDS) }) {
        process.destroyForcibly()
        waited { process.waitFor(FRAME_STOP_GRACE_MILLIS, TimeUnit.MILLISECONDS) }
      }
    }
    drains.forEach { drain ->
      waited {
        drain.join(FRAME_STOP_GRACE_MILLIS)
        !drain.isAlive
      }
    }
  } finally {
    if (interrupted) Thread.currentThread().interrupt()
  }
}
