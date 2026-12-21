package dev.jordond.filmstrip.player.internal

import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import kotlin.test.Test

class Media3FrameLogTest {
  private var clock = 0L
  private val log = Media3FrameLog { clock }

  @Test
  fun `frames handed while recording are read in order with the clock's stamp`() {
    log.start()
    clock = 10
    log.handed(133_333)
    clock = 25
    log.handed(200_000)

    val read = log.stop()

    read.frames.map { it.presentationTimeUs to it.handedNanos }.shouldContainExactly(133_333L to 10L, 200_000L to 25L)
    read.dropped shouldBe 0
  }

  @Test
  fun `a frame handed with the time it reaches the screen keeps that time`() {
    log.start()
    clock = 10
    log.handed(133_333, atNanos = 42)

    log
      .stop()
      .frames
      .single()
      .handedNanos shouldBe 42L
  }

  @Test
  fun `drops reported while recording add up`() {
    log.start()
    log.dropped(2)
    log.dropped(3)

    log.stop().dropped shouldBe 5
  }

  @Test
  fun `nothing is kept before a start`() {
    log.handed(1)
    log.dropped(1)

    val read = log.stop()

    read.frames.shouldBeEmpty()
    read.dropped shouldBe 0
  }

  @Test
  fun `nothing is kept after a stop`() {
    log.start()
    log.handed(1)
    log.stop()
    log.handed(2)
    log.dropped(4)

    val read = log.stop()

    read.frames.shouldBeEmpty()
    read.dropped shouldBe 0
  }

  @Test
  fun `a second start drops the record running`() {
    log.start()
    log.handed(1)
    log.start()
    log.handed(2)

    log
      .stop()
      .frames
      .map { it.presentationTimeUs }
      .shouldContainExactly(2L)
  }
}
