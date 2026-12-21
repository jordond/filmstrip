package dev.jordond.filmstrip.ffmpeg

import dev.jordond.filmstrip.effect.FULL_SHUTTER
import dev.jordond.filmstrip.ffmpeg.internal.lowering.MotionFeed
import dev.jordond.filmstrip.ffmpeg.internal.lowering.MotionPass
import dev.jordond.filmstrip.ffmpeg.internal.motion.MotionFrames
import dev.jordond.filmstrip.ffmpeg.internal.motion.rawFormatNamed
import dev.jordond.filmstrip.ffmpeg.support.MovingFootage
import dev.jordond.filmstrip.ffmpeg.support.Picture
import dev.jordond.filmstrip.geometry.Size
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import kotlin.test.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

class MotionFramesTest {
  @Test
  fun `only the frames a pass shows are blurred`() {
    val shows = listOf(0, 160, 320).map { it.milliseconds }

    blurredIn(listOf(MotionPass(Duration.ZERO, Duration.ZERO, shows, slack = 10.milliseconds))) shouldBe
      listOf(1, 3, 4, 5, 7, 8, 9)
  }

  @Test
  fun `frames ahead of the window a preview opens on are not blurred`() {
    blurredIn(listOf(everyFrame(Duration.ZERO, Duration.ZERO)), opens = 200.milliseconds) shouldBe (4..9).toList()
  }

  @Test
  fun `each pass starts again from its own first frame`() {
    val second = 200.milliseconds

    blurredIn(listOf(everyFrame(Duration.ZERO, Duration.ZERO), everyFrame(second, second))) shouldBe
      listOf(1, 2, 3, 4, 6, 7, 8, 9)
  }

  @Test
  fun `a frame before the clip starts is no reference`() {
    blurredIn(listOf(everyFrame(Duration.ZERO, clipStart = 120.milliseconds))) shouldBe (4..9).toList()
  }

  @Test
  fun `a frame with nothing to blur still waits for the work it queued`() {
    val queued = ArrayDeque<Runnable>()
    val feed = feedOf(listOf(everyFrame(Duration.ZERO, Duration.ZERO)))
    val frames = MotionFrames(feed, Duration.ZERO, SIZE) { queued += it }

    repeat(3) { index ->
      val frame = ByteArray(SIZE.width * SIZE.height * 3 / 2)
      frames.open(frame, FRAME * 5 * index)
      val drawn = frames.blurred(frame, FRAME * 5 * (index + 1))

      drawn.isDone shouldBe false
      while (queued.isNotEmpty()) queued.removeFirst().run()
      (drawn.get() === frame) shouldBe true
    }
  }

  private fun everyFrame(
    opens: Duration,
    clipStart: Duration,
  ) = MotionPass(opens, clipStart, List(FRAMES) { FRAME * it }, slack = FRAME / 2)

  private fun blurredIn(
    passes: List<MotionPass>,
    opens: Duration = Duration.ZERO,
  ): List<Int> {
    val frames = MotionFrames(feedOf(passes), opens, SIZE) { it.run() }
    return (0 until FRAMES).filter { index ->
      val frame =
        Picture(
          SIZE,
          DoubleArray(SIZE.width * SIZE.height) {
            MovingFootage.textureAt(it % SIZE.width - MovingFootage.PAN * index, it / SIZE.width)
          },
        ).planes()
      frames.open(frame, FRAME * index)
      frames.blurred(frame, (FRAME * (index + 1)).takeIf { index < FRAMES - 1 }).get() !== frame
    }
  }

  private fun feedOf(passes: List<MotionPass>): MotionFeed =
    MotionFeed(
      input = 0,
      shutter = FULL_SHUTTER,
      format = rawFormatNamed("yuv420p").shouldNotBeNull(),
      matrix = null,
      isFullRange = false,
      passes = passes,
      end = null,
      prepares = emptyList(),
      sidecars = emptyList(),
    )

  private companion object {
    val SIZE = Size(320, 180)
    val FRAME = 40.milliseconds
    const val FRAMES = 10
  }
}
