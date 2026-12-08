package dev.jordond.filmstrip.player

import dev.jordond.filmstrip.player.internal.JavaSoundSink
import dev.jordond.filmstrip.player.internal.LineProbe
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class JavaSoundSinkTest {
  private val fake = FakeLine()
  private val sink = JavaSoundSink(fake.line)

  @Test
  fun `a write under the current token reaches the line a frame at a time`() =
    runBlocking<Unit> {
      fake.room = 1002
      sink.flush(1)

      sink.write(1, ByteArray(400), 400)

      fake.written shouldBe 400
    }

  @Test
  fun `a write under a replaced token reaches nothing`() =
    runBlocking<Unit> {
      fake.room = 1000
      sink.flush(2)

      sink.write(1, ByteArray(400), 400)

      fake.written shouldBe 0
    }

  @Test
  fun `a write waiting on a full line drops its bytes when a flush replaces its token`() =
    runBlocking<Unit> {
      fake.room = 0
      sink.flush(1)
      val waiting = async(Dispatchers.Default) { sink.write(1, ByteArray(400), 400) }
      delay(100.milliseconds)

      sink.flush(2)
      fake.room = 1000

      withTimeout(5.seconds) { waiting.await() }
      fake.written shouldBe 0
    }

  @Test
  fun `the frames played count from the last flush`() {
    fake.position = 1000
    sink.flush(1)
    fake.position = 1480

    sink.playedFrames shouldBe 480
  }

  @Test
  fun `a closed sink writes nothing and a second close does nothing`() =
    runBlocking<Unit> {
      fake.room = 1000
      sink.flush(1)
      sink.close()
      sink.close()

      sink.write(1, ByteArray(400), 400)

      fake.written shouldBe 0
      fake.closed shouldBe true
    }

  @Test
  fun `a probe that failed opens again later and one that opened stays opened`() {
    var fails = true
    var attempts = 0
    val probe =
      LineProbe {
        attempts++
        if (fails) error("no device")
        fake.line
      }

    probe.opens() shouldBe false
    fails = false
    probe.opens() shouldBe true
    probe.opens() shouldBe true
    attempts shouldBe 2
  }
}
