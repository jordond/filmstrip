package dev.jordond.filmstrip.ffmpeg.internal.process

import dev.jordond.filmstrip.failureDetail
import dev.jordond.filmstrip.ffmpeg.internal.lowering.InputSource
import dev.jordond.filmstrip.ffmpeg.internal.lowering.MOTION_CONTAINER
import dev.jordond.filmstrip.ffmpeg.internal.motion.MotionFrames
import dev.jordond.filmstrip.ffmpeg.internal.motion.NutPart
import dev.jordond.filmstrip.ffmpeg.internal.motion.NutStream
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.security.DigestOutputStream
import java.security.MessageDigest
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executor
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.Semaphore
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

internal actual fun openMotionFeeds(
  sources: List<InputSource.Moving>,
  scratch: Scratch,
  bind: (Int) -> MotionChannels?,
): MotionFeeds {
  val bound = bind(sources.size) ?: throw IOException(UNBOUND)
  return JvmMotionFeeds(
    secret = bound.secret,
    channels = sources.zip(bound.channels).toMap(),
    spools = sources.associateWith { File(scratch.reserve(MOTION_CONTAINER)) },
  )
}

private class JvmMotionFeeds(
  override val secret: ProcessSecret?,
  private val channels: Map<InputSource.Moving, MotionChannel>,
  private val spools: Map<InputSource.Moving, File>,
) : MotionFeeds {
  @Volatile
  private var pumps = emptyList<MotionPump>()

  override fun urlOf(input: InputSource.Moving): String = channels.getValue(input).url

  override fun start(
    runs: List<MotionRun>,
    at: Duration,
  ) {
    val primers = Semaphore(MAX_RUNNING, true)
    pumps =
      runs
        .map { MotionPump(it, channels.getValue(it.source), spools.getValue(it.source), primers) }
        .sortedBy { it.shownFrom }
    reached(at)
    pumps.forEach { it.start() }
  }

  override fun reached(at: Duration) {
    pumps.filter { !it.isWanted && it.shownFrom <= at + WARM_LEAD && it.shownUntil > at }.forEach { pump ->
      if (pumps.count { it.isRunning } >= MAX_RUNNING) return
      pump.want()
    }
  }

  override fun failure(): String? = pumps.firstNotNullOfOrNull { it.failure }

  override fun close() {
    pumps.forEach { it.stop() }
    channels.values.forEach { it.close() }
    pumps.forEach { it.await() }
  }
}

private class ChildRun(
  command: List<String>,
) {
  val process: Process = ProcessBuilder(command).start()
  private val stderr = StderrTail()

  @Volatile
  var isEnded = false
    private set

  private val drain =
    Thread({ runCatching { process.errorReader().forEachLine { synchronized(stderr) { stderr.accept(it) } } } }, NAME)
      .apply {
        isDaemon = true
        start()
      }

  fun end(): String? {
    val code = process.waitFor()
    isEnded = true
    drain.join(STOP_GRACE)
    if (code == 0) return null
    return synchronized(stderr) { stderr.text() }.ifBlank { "ffmpeg exited with $code while it read a moving clip." }
  }

  fun kill() {
    process.destroyForcibly()
    runCatching { process.waitFor(STOP_GRACE, TimeUnit.MILLISECONDS) }
  }
}

private class MotionPump(
  private val run: MotionRun,
  private val channel: MotionChannel,
  private val spool: File,
  private val primers: Semaphore,
) {
  val shownFrom: Duration get() = run.source.feed.shownFrom
  val shownUntil: Duration get() = run.source.feed.shownUntil

  val isWanted: Boolean get() = wanted.count == 0L
  val isRunning: Boolean get() = isWanted && !exhausted

  @Volatile
  var failure: String? = null
    private set

  @Volatile
  private var stopping = false

  @Volatile
  private var ended = false

  @Volatile
  private var exhausted = false

  @Volatile
  private var child: ChildRun? = null

  @Volatile
  private var connection: MotionConnection? = null

  private val wanted = CountDownLatch(1)
  private val read = LinkedBlockingQueue<Outgoing>()
  private val permits = Semaphore(IDLE_FRAMES)
  private val reader = Thread(::readFrames, "$NAME-read").apply { isDaemon = true }
  private val writer = Thread(::writeFrames, "$NAME-write").apply { isDaemon = true }

  fun start() {
    reader.start()
    writer.start()
  }

  fun want() = wanted.countDown()

  fun stop() {
    stopping = true
    child?.kill()
    hangUp()
    reader.interrupt()
    writer.interrupt()
  }

  fun await() {
    listOf(reader, writer).filter { it.isAlive }.forEach { thread -> runCatching { thread.join(STOP_GRACE) } }
  }

  private fun hangUp() {
    runCatching { channel.close() }
    runCatching { connection?.socket?.close() }
  }

  private fun fail(reason: String) {
    if (!stopping && !ended && failure == null) failure = reason
  }

  private fun readFrames() {
    try {
      val primed = if (isWanted) UNPRIMED else prime()
      if (!primed.isWhole) {
        wanted.await()
        remaining(primed).forEach {
          if (it.frame != null) permits.acquire()
          read.add(it)
        }
      }
    } catch (failed: Throwable) {
      fail(failed.reason())
    } finally {
      exhausted = true
      read.add(END)
    }
  }

  private fun prime(): Primed {
    primers.acquire()
    try {
      if (isWanted) return UNPRIMED
      var frames = 0
      val digest = motionDigest()
      DigestOutputStream(spool.outputStream().buffered(), digest).use { file ->
        for (next in outgoing(0)) {
          val bytes = next.writeTo(file) ?: continue
          frames++
          if (frames == primedFrames(bytes)) break
        }
      }
      val isWhole = child?.isEnded == true
      child?.kill()
      read.add(SPOOLED)
      return Primed(frames, isWhole, digest.digest())
    } finally {
      primers.release()
    }
  }

  private fun remaining(primed: Primed): Sequence<Outgoing> =
    run.resumes?.takeIf { primed.frames > 0 }?.let { resumed(it, primed)?.asSequence() } ?: outgoing(primed.frames)

  private fun resumed(
    command: List<String>,
    primed: Primed,
  ): Iterator<Outgoing>? {
    val digest = motionDigest()
    try {
      val frames = iterator { emit(command, 0) }
      DigestOutputStream(OutputStream.nullOutputStream(), digest).use { seen ->
        var count = 0
        while (count < primed.frames && frames.hasNext()) if (frames.next().writeTo(seen) != null) count++
      }
      if (MessageDigest.isEqual(digest.digest(), primed.digest)) return frames
    } catch (_: IOException) {
      if (stopping) return null
    }
    child?.kill()
    return null
  }

  private fun outgoing(skips: Int): Sequence<Outgoing> =
    sequence {
      if (!emit(run.command, skips)) emit(run.firstFrame, skips)
    }

  private suspend fun SequenceScope<Outgoing>.emit(
    command: List<String>,
    skips: Int,
  ): Boolean {
    val spawned = ChildRun(command)
    child = spawned
    if (stopping) {
      spawned.kill()
      return true
    }
    spawned.process.outputStream.close()
    val stream = NutStream(spawned.process.inputStream)
    var frames: MotionFrames? = null
    var waiting: Waiting? = null
    var taken = 0
    while (true) {
      val part =
        try {
          stream.next()
        } catch (cut: IOException) {
          throw IOException(spawned.end() ?: cut.message)
        } ?: break
      if (part.frame == null && frames == null) continue
      val laid =
        frames ?: MotionFrames(run.source.feed, run.opens, checkNotNull(stream.size), motionPool).also { frames = it }
      waiting?.let { if (taken++ >= skips) yield(it.ended(laid, part.time.takeIf { part.frame != null })) }
      waiting = null
      if (part.frame == null) {
        if (taken >= skips) yield(Outgoing(part.head, null, 0))
        continue
      }
      val whole = part.elided + part.frame
      laid.open(whole, part.time)
      waiting = Waiting(part, whole)
    }
    waiting?.let { if (taken++ >= skips) yield(it.ended(frames, null)) }
    spawned.end()?.let { throw IOException(it) }
    return frames != null
  }

  private fun writeFrames() {
    try {
      val opened = channel.accept() ?: return
      connection = opened
      if (stopping) return
      var count = 0
      while (!stopping) {
        val next = read.take()
        if (next === END) break
        val frame = next.frame?.get()
        try {
          if (next === SPOOLED) {
            spool.inputStream().use { it.transferTo(opened.output) }
            spool.delete()
            want()
          } else {
            next.writeTo(opened.output)
          }
        } catch (failed: IOException) {
          if (stopping || readerGone(opened.socket)) return
          throw failed
        }
        if (frame == null) continue
        count++
        if (count == IDLE_FRAMES) permits.release(framesInFlight(frame.size) - IDLE_FRAMES)
        permits.release()
      }
      opened.output.close()
    } catch (failed: Throwable) {
      fail(failed.reason())
    } finally {
      ended = true
      child?.kill()
      hangUp()
      reader.interrupt()
    }
  }
}

private class Primed(
  val frames: Int,
  val isWhole: Boolean,
  val digest: ByteArray,
)

private class Waiting(
  private val part: NutPart,
  private val frame: ByteArray,
) {
  fun ended(
    frames: MotionFrames?,
    next: Duration?,
  ): Outgoing = Outgoing(part.head, checkNotNull(frames).blurred(frame, next), part.elided.size)
}

private class Outgoing(
  val head: ByteArray,
  val frame: CompletableFuture<ByteArray>?,
  val elided: Int,
) {
  fun writeTo(output: OutputStream): Int? {
    val bytes = frame?.get()
    output.write(head)
    bytes?.let { output.write(it, elided, it.size - elided) }
    return bytes?.size
  }
}

private fun Throwable.reason(): String =
  when (this) {
    is ExecutionException, is CompletionException -> cause?.reason() ?: failureDetail()
    is IOException -> message ?: toString()
    else -> failureDetail()
  }

private fun framesInFlight(frameBytes: Int): Int = (MAX_HELD_BYTES / frameBytes).coerceIn(IDLE_FRAMES, MAX_FRAMES)

private val motionPool: Executor by lazy {
  val threads = Runtime.getRuntime().availableProcessors().coerceIn(1, MAX_THREADS)
  ThreadPoolExecutor(threads, threads, IDLE_SECONDS, TimeUnit.SECONDS, LinkedBlockingQueue()) { work ->
    Thread(work, "$NAME-blur").apply { isDaemon = true }
  }.apply { allowCoreThreadTimeOut(true) }
}

private fun motionDigest(): MessageDigest = MessageDigest.getInstance("SHA-256")

private fun primedFrames(frameBytes: Int): Int = DRAWN_AHEAD + (SOCKET_SLACK + frameBytes - 1) / frameBytes

private val UNPRIMED = Primed(0, isWhole = false, digest = ByteArray(0))
private val END = Outgoing(ByteArray(0), null, 0)
private val SPOOLED = Outgoing(ByteArray(0), null, 0)
private val WARM_LEAD = 2.seconds

private const val NAME = "filmstrip-ffmpeg-motion"
private const val UNBOUND = "No local socket could be bound to hand a moving clip to ffmpeg."
private const val STOP_GRACE = 1_000L
private const val IDLE_FRAMES = 3
private const val MAX_FRAMES = 8
private const val MAX_RUNNING = 3
private const val DRAWN_AHEAD = 2
private const val SOCKET_SLACK = 1024 * 1024
private const val MAX_THREADS = 8
private const val IDLE_SECONDS = 5L
private const val MAX_HELD_BYTES = 128 * 1024 * 1024
