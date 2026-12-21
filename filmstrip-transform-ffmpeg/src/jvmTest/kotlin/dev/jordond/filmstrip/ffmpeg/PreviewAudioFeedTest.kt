package dev.jordond.filmstrip.ffmpeg

import dev.jordond.filmstrip.ffmpeg.internal.preview.PreviewAudioFeed
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import java.io.IOException
import java.net.StandardProtocolFamily
import java.net.UnixDomainSocketAddress
import java.nio.ByteBuffer
import java.nio.channels.SocketChannel
import java.nio.file.Files
import java.nio.file.Paths
import java.nio.file.attribute.PosixFilePermissions
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertFailsWith
import kotlin.time.Duration.Companion.milliseconds

class PreviewAudioFeedTest {
  private val opened = mutableListOf<PreviewAudioFeed>()

  @AfterTest
  fun closeFeeds() = opened.forEach { it.close() }

  @Test
  fun `the feed is a unix socket in a directory only its owner can enter`() {
    val feed = bound()

    feed.url.startsWith("unix:") shouldBe true
    val directory = Paths.get(feed.url.removePrefix("unix:")).parent
    Files.getPosixFilePermissions(directory) shouldBe PosixFilePermissions.fromString("rwx------")
  }

  @Test
  fun `a connection after the first cannot supply the audio`() =
    runBlocking<Unit> {
      val feed = bound()
      val ffmpeg = connect(feed.url)
      ffmpeg.write(ByteBuffer.wrap(byteArrayOf(1, 2, 3, 4)))

      val read = ByteArray(16)
      feed.read(read) shouldBe 4

      assertFailsWith<IOException> { connect(feed.url).close() }
      ffmpeg.close()
      feed.read(read) shouldBe -1
    }

  @Test
  fun `closing the feed removes the socket`() {
    val feed = bound()

    feed.close()

    assertFailsWith<IOException> { connect(feed.url).close() }
    Files.exists(Paths.get(feed.url.removePrefix("unix:")).parent) shouldBe false
  }

  @Test
  fun `ffmpeg connecting after a slow start still supplies the audio`() =
    runBlocking<Unit> {
      val feed = bound()
      val read = ByteArray(16)
      val pending = async { feed.read(read) }

      delay(LATE)
      pending.isCompleted shouldBe false
      val ffmpeg = connect(feed.url)
      ffmpeg.write(ByteBuffer.wrap(byteArrayOf(1, 2, 3, 4)))

      pending.await() shouldBe 4
      ffmpeg.close()
    }

  @Test
  fun `closing the feed ends a read that is waiting for ffmpeg`() =
    runBlocking<Unit> {
      val feed = bound()
      val pending = async { feed.read(ByteArray(16)) }

      delay(LATE)
      feed.close()

      pending.await() shouldBe -1
    }

  @Test
  fun `a root too long for a socket path cannot bind and leaves nothing behind`() {
    val root = Files.createDirectories(Files.createTempDirectory("fs-long").resolve("d".repeat(LONG_NAME)))

    PreviewAudioFeed.canBind(root) shouldBe false

    Files.list(root).use { it.count() } shouldBe 0
    PreviewAudioFeed.canBind() shouldBe true
  }

  private fun bound(): PreviewAudioFeed = PreviewAudioFeed.bind().shouldNotBeNull().also { opened += it }

  private fun connect(url: String): SocketChannel =
    SocketChannel.open(StandardProtocolFamily.UNIX).also {
      try {
        it.connect(UnixDomainSocketAddress.of(url.removePrefix("unix:")))
      } catch (failed: IOException) {
        it.close()
        throw failed
      }
    }

  private companion object {
    val LATE = 600.milliseconds

    const val LONG_NAME = 100
  }
}
