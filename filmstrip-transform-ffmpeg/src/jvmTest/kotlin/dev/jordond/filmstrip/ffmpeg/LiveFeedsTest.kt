package dev.jordond.filmstrip.ffmpeg

import dev.jordond.filmstrip.effect.LiveInput
import dev.jordond.filmstrip.effects.filters.film.FilmSignal
import dev.jordond.filmstrip.ffmpeg.internal.lowering.InputSource
import dev.jordond.filmstrip.ffmpeg.internal.lowering.startTick
import dev.jordond.filmstrip.ffmpeg.internal.process.LiveBinding
import dev.jordond.filmstrip.ffmpeg.internal.process.LiveFeedRequest
import dev.jordond.filmstrip.ffmpeg.internal.process.LiveFeeds
import dev.jordond.filmstrip.ffmpeg.internal.process.PrivateChannel
import dev.jordond.filmstrip.ffmpeg.internal.process.bindLiveFeeds
import dev.jordond.filmstrip.ffmpeg.internal.process.readerGone
import dev.jordond.filmstrip.ffmpeg.internal.process.writePlanes
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.types.shouldBeInstanceOf
import java.io.IOException
import java.io.OutputStream
import java.net.StandardProtocolFamily
import java.net.UnixDomainSocketAddress
import java.nio.channels.Channels
import java.nio.channels.SocketChannel
import java.nio.file.Files
import java.nio.file.Paths
import java.nio.file.attribute.PosixFilePermissions
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertFailsWith
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

class LiveFeedsTest {
  private val opened = mutableListOf<LiveFeeds>()

  @AfterTest
  fun closeFeeds() = opened.forEach { it.close() }

  @Test
  fun `a feed started before anything connects opens on its first tick`() {
    val source = sourceOf { tick -> ByteArray(WIDTH * HEIGHT) { tick.toByte() } }
    val (feeds, url) = bound(source, START)

    feeds.start()
    Thread.sleep(SETTLE.inWholeMilliseconds)

    connect(url).use { socket ->
      val read = Channels.newInputStream(socket).readNBytes(FRAME_BYTES * 2)
      read[0] shouldBe START.toByte()
      read[WIDTH * HEIGHT] shouldBe NEUTRAL
      read[FRAME_BYTES - 1] shouldBe NEUTRAL
      read[FRAME_BYTES] shouldBe (START + 1).toByte()
    }
  }

  @Test
  fun `closing during a write leaves no socket and no thread`() {
    val drawn = AtomicInteger()
    val source =
      sourceOf { tick ->
        drawn.incrementAndGet()
        ByteArray(WIDTH * HEIGHT) { tick.toByte() }
      }
    val (feeds, url) = bound(source, START)
    feeds.start()

    connect(url).use {
      var last = -1
      val deadline = TimeSource.Monotonic.markNow() + BOUND
      while (last != drawn.get() && deadline.hasNotPassedNow()) {
        last = drawn.get()
        Thread.sleep(SETTLE.inWholeMilliseconds)
      }

      val started = TimeSource.Monotonic.markNow()
      feeds.close()
      (started.elapsedNow() < BOUND) shouldBe true
    }

    awaitNoFeedThreads(url)
    feeds.failure().shouldBeNull()
    assertFailsWith<IOException> { connect(url).close() }
  }

  @Test
  fun `closing before anything connects breaks the accept`() {
    val (feeds, url) = bound(sourceOf { ByteArray(WIDTH * HEIGHT) }, START)
    feeds.start()

    feeds.close()

    awaitNoFeedThreads(url)
    feeds.failure().shouldBeNull()
    assertFailsWith<IOException> { connect(url).close() }
  }

  @Test
  fun `closing a feed that never started frees its port`() {
    val (feeds, url) = bound(sourceOf { ByteArray(WIDTH * HEIGHT) }, START)

    feeds.close()

    assertFailsWith<IOException> { connect(url).close() }
  }

  @Test
  fun `the reader going away is a normal end`() {
    val (feeds, url) = bound(sourceOf { ByteArray(WIDTH * HEIGHT) }, START)
    feeds.start()

    connect(url).use { Channels.newInputStream(it).readNBytes(FRAME_BYTES) }

    awaitNoFeedThreads(url)
    feeds.failure().shouldBeNull()
  }

  @Test
  fun `a plane that cannot be drawn fails by name and ends the stream`() {
    val source =
      sourceOf { tick ->
        check(tick < START + 1) { "no plane at tick $tick" }
        ByteArray(WIDTH * HEIGHT)
      }
    val (feeds, url) = bound(source, START)
    feeds.start()

    connect(url).use { socket ->
      Channels.newInputStream(socket).readAllBytes().size shouldBe FRAME_BYTES
    }

    awaitNoFeedThreads(url)
    feeds.failure().shouldNotBeNull() shouldContain "no plane at tick ${START + 1}"
  }

  @Test
  fun `a plane of the wrong size fails by name`() {
    val (feeds, url) = bound(sourceOf { ByteArray(1) }, START)
    feeds.start()

    connect(url).use { Channels.newInputStream(it).readAllBytes().size shouldBe 0 }

    awaitNoFeedThreads(url)
    feeds.failure().shouldNotBeNull() shouldContain "holds 1 bytes"
  }

  @Test
  fun `a plane that throws an error fails the feed rather than ending it quietly`() {
    val (feeds, url) = bound(sourceOf { throw OutOfMemoryError("no room for a plane") }, START)
    feeds.start()

    connect(url).use { Channels.newInputStream(it).readAllBytes().size shouldBe 0 }

    awaitNoFeedThreads(url)
    feeds.failure().shouldNotBeNull() shouldContain "no room for a plane"
  }

  @Test
  fun `a failed write with the reader gone ends the feed with no failure`() {
    val drawn = AtomicInteger()
    val request =
      LiveFeedRequest(
        sourceOf {
          drawn.incrementAndGet()
          ByteArray(WIDTH * HEIGHT)
        },
        START,
      )

    writePlanes(request, failingWrites("Datenübergabe unterbrochen"), { false }, { true })

    drawn.get() shouldBe 1
  }

  @Test
  fun `a failed write with the reader still there fails by the write's own words`() {
    val request = LiveFeedRequest(sourceOf { ByteArray(WIDTH * HEIGHT) }, START)

    assertFailsWith<IOException> {
      writePlanes(request, failingWrites("No buffer space available"), { false }, { false })
    }.message shouldBe "No buffer space available"
  }

  @Test
  fun `a failed write while stopping never asks after the reader`() {
    val request = LiveFeedRequest(sourceOf { ByteArray(WIDTH * HEIGHT) }, START)

    writePlanes(request, failingWrites("Socket closed"), { failedOnce() }, { error("asked after the reader") })
  }

  @Test
  fun `a silent reader means it is still there`() {
    pair { server, _ -> readerGone(server) shouldBe false }
  }

  @Test
  fun `a closed reader means it has gone`() {
    pair { server, client ->
      client.close()
      readerGone(server) shouldBe true
    }
  }

  @Test
  fun `a byte from the reader means it is still there`() {
    pair { server, client ->
      client.write(java.nio.ByteBuffer.wrap(byteArrayOf(1)))
      Thread.sleep(SETTLE.inWholeMilliseconds)
      readerGone(server) shouldBe false
    }
  }

  @Test
  fun `a feed is a unix socket in a directory only its owner can enter`() {
    val (_, url) = bound(sourceOf { ByteArray(WIDTH * HEIGHT) }, START)

    url.startsWith("unix:") shouldBe true
    val directory = Paths.get(url.removePrefix("unix:")).parent
    Files.getPosixFilePermissions(directory) shouldBe PosixFilePermissions.fromString("rwx------")
  }

  @Test
  fun `a second connection cannot supply the stream once the first is accepted`() {
    val source = sourceOf { tick -> ByteArray(WIDTH * HEIGHT) { tick.toByte() } }
    val (feeds, url) = bound(source, START)
    feeds.start()

    connect(url).use { first ->
      Channels.newInputStream(first).readNBytes(FRAME_BYTES)
      assertFailsWith<IOException> { connect(url).close() }
    }
  }

  @Test
  fun `a plane of the wrong size throws on its way to a closed reader`() {
    val request = LiveFeedRequest(sourceOf { ByteArray(1) }, START)

    assertFailsWith<IllegalStateException> {
      writePlanes(
        request,
        OutputStream.nullOutputStream(),
        { false },
        { false },
      )
    }.message
      .shouldNotBeNull() shouldContain "holds 1 bytes"
  }

  @Test
  fun `the first tick sits a second ahead of the clock, floored at zero`() {
    val source = { origin: Duration -> InputSource.Live(inputOf { ByteArray(0) }, origin) }

    source(Duration.ZERO).startTick(Duration.ZERO) shouldBe 0
    source(500.milliseconds).startTick(Duration.ZERO) shouldBe 0
    source(3.seconds).startTick(500.milliseconds) shouldBe 60
    source(Duration.ZERO).startTick(1250.milliseconds) shouldBe 6
  }

  private var stopChecks = 0

  private fun failedOnce() = stopChecks++ > 0

  private fun failingWrites(message: String) =
    object : OutputStream() {
      override fun write(byte: Int) = throw IOException(message)
    }

  private fun pair(block: (SocketChannel, SocketChannel) -> Unit) {
    val channel = PrivateChannel.bind().shouldNotBeNull()
    val client = connect(channel.url)
    val server = channel.accept(BOUND.inWholeMilliseconds).shouldNotBeNull()
    try {
      block(server, client)
    } finally {
      runCatching { client.close() }
      runCatching { server.close() }
    }
  }

  private fun sourceOf(plane: (Int) -> ByteArray) = InputSource.Live(inputOf(plane), Duration.ZERO)

  private fun inputOf(plane: (Int) -> ByteArray) =
    LiveInput("plane", WIDTH, HEIGHT, RATE, "test", plane, FilmSignal::grainTickOpening)

  private fun bound(
    source: InputSource.Live,
    start: Int,
  ): Pair<LiveFeeds, String> {
    val feeds =
      bindLiveFeeds(listOf(LiveFeedRequest(source, start))).shouldBeInstanceOf<LiveBinding.Bound>().feeds
    opened += feeds
    return feeds to feeds.urlOf(source)
  }

  private fun connect(url: String): SocketChannel =
    SocketChannel.open(StandardProtocolFamily.UNIX).also {
      try {
        it.connect(UnixDomainSocketAddress.of(url.removePrefix("unix:")))
      } catch (failed: IOException) {
        it.close()
        throw failed
      }
    }

  private fun awaitNoFeedThreads(url: String) {
    val name = "filmstrip-ffmpeg-live-${Paths.get(url.removePrefix("unix:")).parent.fileName}"
    val deadline = TimeSource.Monotonic.markNow() + BOUND
    while (Thread.getAllStackTraces().keys.any { it.name == name } && deadline.hasNotPassedNow()) {
      Thread.sleep(SETTLE.inWholeMilliseconds)
    }
    Thread.getAllStackTraces().keys.count { it.name == name } shouldBe 0
  }

  private companion object {
    const val WIDTH = 64
    const val HEIGHT = 36
    const val FRAME_BYTES = WIDTH * HEIGHT * 3 / 2
    const val RATE = 24.0
    const val START = 7
    const val NEUTRAL: Byte = -128
    val SETTLE = 50.milliseconds
    val BOUND = 5.seconds
  }
}
