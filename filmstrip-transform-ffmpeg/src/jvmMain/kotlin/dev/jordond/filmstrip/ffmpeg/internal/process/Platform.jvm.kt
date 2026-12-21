package dev.jordond.filmstrip.ffmpeg.internal.process

import dev.jordond.filmstrip.internal.sampleTableOverrunOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import java.io.BufferedReader
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.file.Files
import java.nio.file.InvalidPathException
import java.nio.file.Paths
import java.nio.file.attribute.BasicFileAttributes
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Duration

internal actual class ProcessRunner actual constructor(
  private val stopGrace: Duration,
) {
  actual suspend fun capture(
    command: List<String>,
    timeout: Duration,
  ): ProcessOutput =
    withContext(Dispatchers.IO) {
      val stdout = StringBuilder()
      val stderr = StringBuilder()
      val code =
        try {
          drain(command, timeout, stdout::appendLine, stderr::appendLine)
        } catch (cause: IOException) {
          return@withContext ProcessOutput(SPAWN_FAILED, "", cause.toString())
        }

      ProcessOutput(code, stdout.toString(), stderr.toString())
    }

  actual suspend fun run(
    command: List<String>,
    timeout: Duration,
    onStdout: (String) -> Unit,
    onStderr: (String) -> Unit,
    secret: ProcessSecret?,
  ): Int =
    withContext(Dispatchers.IO) {
      try {
        drain(command, timeout, onStdout, { onStderr(secret.hiddenIn(it)) }, secret)
      } catch (e: IOException) {
        onStderr(e.toString())
        SPAWN_FAILED
      }
    }

  actual suspend fun frames(
    command: List<String>,
    secret: ProcessSecret?,
  ): FrameStream {
    var opened: FrameStream? = null
    try {
      return withContext(Dispatchers.IO) {
        JvmFrameStream(ProcessBuilder(command).holding(secret).start(), secret).also { opened = it }
      }
    } catch (cancelled: CancellationException) {
      opened?.close()
      throw cancelled
    }
  }

  private suspend fun drain(
    command: List<String>,
    timeout: Duration,
    onStdout: (String) -> Unit,
    onStderr: (String) -> Unit,
    secret: ProcessSecret? = null,
  ): Int {
    val process =
      withContext(Dispatchers.IO) {
        ProcessBuilder(command).holding(secret).start()
      }

    val stopped = AtomicBoolean(false)
    try {
      return coroutineScope {
        val out = launch { runInterruptible { readLines(process.inputReader(), stopped, onStdout) } }
        val err = launch { runInterruptible { readLines(process.errorReader(), stopped, onStderr) } }
        val exited =
          try {
            runInterruptible { awaitDeadline(process, timeout) }
          } catch (cancelled: CancellationException) {
            stopped.set(true)
            stopTree(process)
            throw cancelled
          }
        if (!exited) {
          stopped.set(true)
          stopTree(process)
        }
        out.join()
        err.join()
        if (exited) process.exitValue() else TIMED_OUT
      }
    } finally {
      if (process.isAlive) stopTree(process)
    }
  }

  private fun stopTree(process: Process) {
    val descendants = process.descendants().toList()
    val interrupted = Thread.interrupted()
    try {
      stop(process)
      descendants.forEach(ProcessHandle::destroy)
      runCatching {
        CompletableFuture
          .allOf(*descendants.map { it.onExit() }.toTypedArray())
          .get(stopGrace.inWholeMilliseconds, TimeUnit.MILLISECONDS)
      }
      descendants.filter(ProcessHandle::isAlive).forEach(ProcessHandle::destroyForcibly)
      runCatching { process.inputStream.close() }
      runCatching { process.errorStream.close() }
    } finally {
      if (interrupted) Thread.currentThread().interrupt()
    }
  }

  private fun readLines(
    reader: BufferedReader,
    stopped: AtomicBoolean,
    onLine: (String) -> Unit,
  ) {
    try {
      reader.forEachLine(onLine)
    } catch (failure: IOException) {
      if (!stopped.get()) throw failure
    }
  }

  private fun stop(process: Process) {
    val interrupted = Thread.interrupted()
    try {
      runCatching {
        process.outputWriter().apply {
          write("q\n")
          flush()
        }
      }

      if (awaitExit(process)) return

      process.destroy()

      if (awaitExit(process)) return

      process.destroyForcibly()
    } finally {
      if (interrupted) Thread.currentThread().interrupt()
    }
  }

  private fun awaitDeadline(
    process: Process,
    timeout: Duration,
  ): Boolean {
    if (!timeout.isInfinite()) return process.waitFor(timeout.inWholeMilliseconds, TimeUnit.MILLISECONDS)
    process.waitFor()
    return true
  }

  private fun awaitExit(process: Process): Boolean =
    runCatching { process.waitFor(stopGrace.inWholeMilliseconds, TimeUnit.MILLISECONDS) }.getOrDefault(false)
}

private fun ProcessBuilder.holding(secret: ProcessSecret?): ProcessBuilder =
  apply { secret?.let { environment()[it.variable] = it.value } }

private fun ProcessSecret?.hiddenIn(text: String): String = this?.hiddenIn(text) ?: text

private val exclusion = Any()

internal actual fun <T> exclusively(block: () -> T): T = synchronized(exclusion, block)

internal actual fun environmentVariable(name: String): String? = System.getenv(name)?.takeIf { it.isNotBlank() }

internal actual fun pathEntries(): List<String> =
  System
    .getenv("PATH")
    .orEmpty()
    .split(File.pathSeparatorChar)
    .filter { it.isNotBlank() }

internal actual fun executableSuffixes(): List<String> {
  val windows = System.getProperty("os.name").orEmpty().startsWith("Windows", ignoreCase = true)
  if (!windows) return listOf("")
  val ext = System.getenv("PATHEXT").orEmpty().ifBlank { ".EXE;.CMD;.BAT" }
  return ext.split(';').filter { it.isNotBlank() }
}

internal actual fun absolutePathOf(path: String): String = File(path).absolutePath

internal actual suspend fun <T> interruptibly(block: () -> T): T = runInterruptible(Dispatchers.IO, block)

internal actual fun fileStampOf(path: String): FileStamp? =
  try {
    val attributes = Files.readAttributes(Paths.get(path), BasicFileAttributes::class.java)
    FileStamp(attributes.size(), attributes.lastModifiedTime().to(TimeUnit.NANOSECONDS))
  } catch (_: IOException) {
    null
  } catch (_: InvalidPathException) {
    null
  }

private class JvmFrameStream(
  private val process: Process,
  private val secret: ProcessSecret?,
) : FrameStream {
  private val stderr = StderrTail()
  private val closed = AtomicBoolean(false)
  private val output = process.inputStream

  private val drain =
    Thread {
      runCatching {
        process.errorReader().forEachLine { line ->
          synchronized(stderr) { stderr.accept(secret.hiddenIn(line)) }
        }
      }
    }.apply {
      name = "filmstrip-ffmpeg-stderr-${process.pid()}"
      isDaemon = true
      start()
    }

  override val processId: Long? get() = runCatching { process.pid() }.getOrNull()

  override val isAlive: Boolean get() = process.isAlive

  override suspend fun read(frame: ByteArray): Boolean =
    withContext(Dispatchers.IO) {
      runInterruptible {
        runCatching { output.readNBytes(frame, 0, frame.size) }.getOrDefault(0) == frame.size
      }
    }

  override suspend fun exitStatus(): Int? {
    if (closed.get()) return null
    if (!process.isAlive && process.exitValue() == 0) return 0
    return withContext(Dispatchers.IO) {
      runInterruptible {
        val exited = !closed.get() && awaitExit(process, FRAME_EXIT_GRACE_MILLIS)
        if (exited) drain.join(FRAME_EXIT_GRACE_MILLIS)
        if (exited && !closed.get()) process.exitValue() else null
      }
    }
  }

  override fun errors(): String = synchronized(stderr) { stderr.text() }

  override fun close() {
    if (!closed.compareAndSet(false, true)) return
    runCatching { output.close() }
    process.destroy()
    if (!awaitFrameExit(process)) {
      process.destroyForcibly()
      awaitFrameExit(process)
    }
    drain.interrupt()
  }
}

private fun awaitFrameExit(process: Process): Boolean = awaitExit(process, FRAME_STOP_GRACE_MILLIS)

private fun awaitExit(
  process: Process,
  millis: Long,
): Boolean = runCatching { process.waitFor(millis, TimeUnit.MILLISECONDS) }.getOrDefault(false)

internal actual suspend fun sampleTableOverrunAt(path: String): Long? =
  withContext(Dispatchers.IO) {
    try {
      RandomAccessFile(path, "r").use { file ->
        sampleTableOverrunOf(file.length()) { start, count ->
          val bytes = ByteArray(count)
          file.seek(start)
          var filled = 0
          while (filled < count) {
            val read = file.read(bytes, filled, count - filled)
            if (read < 0) break
            filled += read
          }
          bytes.copyOf(filled)
        }
      }
    } catch (unopened: IOException) {
      null
    }
  }
