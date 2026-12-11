package dev.jordond.filmstrip.ffmpeg.internal.process

import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

internal expect class ProcessRunner(
  stopGrace: Duration = STOP_GRACE_MILLIS.milliseconds,
) {
  suspend fun capture(
    command: List<String>,
    timeout: Duration,
  ): ProcessOutput

  suspend fun run(
    command: List<String>,
    timeout: Duration,
    onStdout: (String) -> Unit,
    onStderr: (String) -> Unit,
    secret: ProcessSecret? = null,
  ): Int

  suspend fun frames(
    command: List<String>,
    secret: ProcessSecret? = null,
  ): FrameStream
}

internal class ProcessSecret(
  val variable: String,
  val value: String,
  private val token: String,
) {
  fun hiddenIn(text: String): String = text.replace(token, HIDDEN)
}

private const val HIDDEN = "***"

internal interface FrameStream {
  val processId: Long?

  val isAlive: Boolean

  suspend fun read(frame: ByteArray): Boolean

  suspend fun exitStatus(): Int?

  fun errors(): String

  fun close()
}

internal class ProcessOutput(
  val exitCode: Int,
  val stdout: String,
  val stderr: String,
) {
  val started: Boolean get() = exitCode != SPAWN_FAILED

  val timedOut: Boolean get() = exitCode == TIMED_OUT
}

internal const val SPAWN_FAILED: Int = -1

internal const val TIMED_OUT: Int = -2

internal const val STOP_GRACE_MILLIS: Long = 5_000

internal const val FRAME_STOP_GRACE_MILLIS: Long = 250

internal const val FRAME_EXIT_GRACE_MILLIS: Long = 1_000

internal expect fun <T> exclusively(block: () -> T): T

internal expect fun environmentVariable(name: String): String?

internal expect fun pathEntries(): List<String>

internal expect fun executableSuffixes(): List<String>

internal expect fun absolutePathOf(path: String): String

internal data class FileStamp(
  val size: Long,
  val modifiedNanos: Long,
)

internal expect fun fileStampOf(path: String): FileStamp?

internal expect suspend fun <T> interruptibly(block: () -> T): T

internal expect suspend fun sampleTableOverrunAt(path: String): Long?
