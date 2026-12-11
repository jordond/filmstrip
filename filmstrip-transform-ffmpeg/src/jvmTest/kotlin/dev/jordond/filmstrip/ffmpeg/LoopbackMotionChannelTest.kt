package dev.jordond.filmstrip.ffmpeg

import dev.jordond.filmstrip.ffmpeg.internal.process.FfmpegVersion
import dev.jordond.filmstrip.ffmpeg.internal.process.MotionConnection
import dev.jordond.filmstrip.ffmpeg.internal.process.Toolchain
import dev.jordond.filmstrip.ffmpeg.internal.process.bindLoopbackMotion
import dev.jordond.filmstrip.ffmpeg.internal.process.bindMotionChannels
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldEndWith
import io.kotest.matchers.string.shouldStartWith
import java.net.BindException
import java.net.ConnectException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URI
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertFailsWith

class LoopbackMotionChannelTest {
  private val bound = bindLoopbackMotion(2).shouldNotBeNull()
  private val channel = bound.channels.first()
  private val secret = bound.secret.shouldNotBeNull()
  private val address = URI("${secret.value}ipfs/0")
  private val accepted = CompletableFuture.supplyAsync { channel.accept() }

  @AfterTest
  fun hangUp() = bound.channels.forEach { it.close() }

  @Test
  fun `only the path it was given is answered`() {
    listOf("/", "/${"0".repeat(64)}", "${address.path}0", address.path.dropLast(1)).forEach { path ->
      asking("GET $path HTTP/1.1").use { it.reply() shouldStartWith "HTTP/1.1 404" }
    }
    asking("POST ${address.path} HTTP/1.1").use { it.reply() shouldStartWith "HTTP/1.1 404" }
    accepted.isDone shouldBe false

    asking("GET ${address.path} HTTP/1.1").use { reader ->
      val connection = admitted().shouldNotBeNull()
      connection.output.write("frames".toByteArray())
      connection.output.write("more".toByteArray())
      connection.output.close()

      val (head, body) = reader.reply().split("\r\n\r\n", limit = 2)
      head shouldStartWith "HTTP/1.1 200"
      body shouldBe "6\r\nframes\r\n4\r\nmore\r\n0\r\n\r\n"
    }
  }

  @Test
  fun `a caller that says nothing holds nobody up`() {
    Socket().use { silent ->
      silent.connect(InetSocketAddress(address.host, address.port))
      asking("GET ${address.path} HTTP/1.1").use { admitted().shouldNotBeNull() }
    }
  }

  @Test
  fun `callers that hang up at once cost the reader nothing`() {
    repeat(40) { call ->
      Socket(address.host, address.port).use { caller ->
        if (call % 2 == 0) caller.getOutputStream().write("GET /wrong".toByteArray())
        caller.setSoLinger(true, 0)
      }
    }
    accepted.isDone shouldBe false

    asking("GET ${address.path} HTTP/1.1").use { reader ->
      val connection = admitted().shouldNotBeNull()
      connection.output.write("frames".toByteArray())
      connection.output.close()
      reader.reply() shouldEndWith "\r\n\r\n6\r\nframes\r\n0\r\n\r\n"
    }
  }

  @Test
  fun `nobody is let in after the first and the port stays taken until every reader is done`() {
    asking("GET ${address.path} HTTP/1.1").use { reader ->
      val connection = admitted().shouldNotBeNull()
      asking("GET ${address.path} HTTP/1.1").use { it.reply() shouldStartWith "HTTP/1.1 404" }
      assertFailsWith<BindException> { ServerSocket(address.port, 1, InetAddress.getByName(address.host)).close() }

      connection.output.write("frames".toByteArray())
      connection.output.close()
      reader.reply() shouldEndWith "\r\n\r\n6\r\nframes\r\n0\r\n\r\n"
    }
    channel.close()
    asking("GET ${address.path} HTTP/1.1").use { it.reply() shouldStartWith "HTTP/1.1 404" }

    bound.channels.last().close()
    assertFailsWith<ConnectException> { asking("GET / HTTP/1.1").close() }
  }

  @Test
  fun `each reader is handed the one it asked for`() {
    val last = CompletableFuture.supplyAsync { bound.channels.last().accept() }

    asking("GET ${address.path.dropLast(1)}1 HTTP/1.1").use { last.get(1, TimeUnit.SECONDS).shouldNotBeNull() }

    accepted.isDone shouldBe false
  }

  @Test
  fun `it listens on the loopback alone under a path of its own`() {
    val other = bindLoopbackMotion(1).shouldNotBeNull()
    other.channels.forEach { it.close() }

    address.host shouldBe "127.0.0.1"
    (URI(other.secret.shouldNotBeNull().value).path == URI(secret.value).path) shouldBe false
  }

  @Test
  fun `the address ffmpeg is told holds no secret`() {
    bound.channels.map { it.url } shouldBe listOf("ipfs://0", "ipfs://1")
    secret.hiddenIn("Unable to open ${secret.value}ipfs/0") shouldBe
      "Unable to open http://127.0.0.1:${address.port}/***/ipfs/0"
  }

  @Test
  fun `a build with unix sockets is never read over the loopback`() {
    val both =
      Toolchain(
        "ffmpeg",
        "ffprobe",
        FfmpegVersion("ffmpeg 8.0", 8, 0),
        emptySet(),
        emptySet(),
        setOf("unix", "http", "ipfs"),
      )

    bindMotionChannels(both, 1, bindUnix = { null }).shouldBeNull()
  }

  @Test
  fun `closing it ends the wait`() {
    channel.close()

    admitted().shouldBeNull()
  }

  private fun admitted(): MotionConnection? = accepted.get(1, TimeUnit.SECONDS)

  private fun asking(line: String): Socket =
    Socket(address.host, address.port).apply {
      soTimeout = REPLY_MILLIS
      getOutputStream().write("$line\r\nHost: x\r\n\r\n".toByteArray())
    }

  private fun Socket.reply(): String = getInputStream().readAllBytes().decodeToString()

  private companion object {
    const val REPLY_MILLIS = 5_000
  }
}
