package dev.jordond.filmstrip.ffmpeg

import dev.jordond.filmstrip.codec.Bitrate
import dev.jordond.filmstrip.color.ArgbColor
import dev.jordond.filmstrip.edit.Clip
import dev.jordond.filmstrip.edit.ClipSpeed
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.LayerPlacement
import dev.jordond.filmstrip.edit.SpeedPoint
import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.edit.Track
import dev.jordond.filmstrip.edit.TrackContent
import dev.jordond.filmstrip.edit.Transition
import dev.jordond.filmstrip.edit.TransitionKind
import dev.jordond.filmstrip.effect.EffectSpec
import dev.jordond.filmstrip.effect.FULL_SHUTTER
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.export.VideoRate
import dev.jordond.filmstrip.ffmpeg.support.BYTE
import dev.jordond.filmstrip.ffmpeg.support.FilterFrames
import dev.jordond.filmstrip.ffmpeg.support.Moves
import dev.jordond.filmstrip.ffmpeg.support.MovingFootage
import dev.jordond.filmstrip.ffmpeg.support.hostFfmpeg
import dev.jordond.filmstrip.geometry.NormalizedRect
import dev.jordond.filmstrip.media.MediaSource
import io.kotest.assertions.withClue
import io.kotest.matchers.ints.shouldBeGreaterThan
import io.kotest.matchers.ints.shouldBeLessThanOrEqual
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.runBlocking
import java.io.File
import kotlin.math.abs
import kotlin.test.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class FfmpegMotionBlurMediaTest {
  private val draw = FilterFrames(Moves.RESOLVER)

  @Test
  fun `a moving clip blurs along its motion and its first frame stays sharp`() =
    runBlocking<Unit> {
      val footage = MovingFootage(MovingFootage.timesAt(25, 12))
      val (first, _) = assertBlurs(footage.sharp, footage.blurred(), 8)
      first shouldBe draw.frames(one(footage.sharp, Moves.STILL), Duration.ZERO, 1).single()
    }

  @Test
  fun `a shutter open for half as long blurs half as far`() =
    runBlocking<Unit> {
      val footage = MovingFootage(MovingFootage.timesAt(25, 8))
      assertBlurs(
        footage.sharp,
        footage.blurred(shutter = FULL_SHUTTER / 2),
        6,
        moves = Moves(FULL_SHUTTER / 2),
      )
    }

  @Test
  fun `footage of any rate blurs by the time between its frames`() =
    runBlocking<Unit> {
      listOf(24, 60, 120).forEach { rate ->
        val footage = MovingFootage(MovingFootage.timesAt(rate, rate / 2))
        withClue("$rate fps") { assertBlurs(footage.sharp, footage.blurred(), 8) }
      }
    }

  @Test
  fun `footage with uneven times blurs by the time between its frames`() =
    runBlocking<Unit> {
      val gaps = listOf(20, 55, 33, 130, 40)
      val times = List(20) { gaps[it % gaps.size] }.runningFold(0) { at, gap -> at + gap }.map { it.milliseconds }
      val footage = MovingFootage(times)
      assertBlurs(footage.sharp, footage.blurred(), 20)
    }

  @Test
  fun `a slowed clip keeps the blur on every frame it holds`() =
    runBlocking<Unit> {
      val footage = MovingFootage(MovingFootage.timesAt(25, 12))
      assertBlurs(footage.sharp, footage.blurred(), 16, speed = ClipSpeed.Constant(0.5))
    }

  @Test
  fun `a sped up clip reads its motion off frames it never shows`() =
    runBlocking<Unit> {
      val footage = MovingFootage(MovingFootage.timesAt(25, 24))
      assertBlurs(footage.sharp, footage.blurred(), 8, speed = ClipSpeed.Constant(2.0))
    }

  @Test
  fun `a ramped clip blurs each frame it shows`() =
    runBlocking<Unit> {
      val footage = MovingFootage(MovingFootage.timesAt(25, 25))
      val ramp = ClipSpeed.Ramp(listOf(SpeedPoint(Duration.ZERO, 0.5), SpeedPoint(960.milliseconds, 2.0)))
      assertBlurs(footage.sharp, footage.blurred(), 15, speed = ramp)
    }

  @Test
  fun `a trimmed clip opens sharp and blurs after`() =
    runBlocking<Unit> {
      val footage = MovingFootage(MovingFootage.timesAt(25, 30))
      val trim = TimeRange(400.milliseconds, 1000.milliseconds)
      val (first, _) = assertBlurs(footage.sharp, footage.blurred(clipStart = trim.start), 10, trim = trim)
      first shouldBe draw.frames(one(footage.sharp, Moves.STILL, trim), Duration.ZERO, 1).single()
    }

  @Test
  fun `a cut inside a clip stays sharp`() =
    runBlocking<Unit> {
      val footage =
        MovingFootage(
          MovingFootage.timesAt(25, 12),
          picture = { frame, x, y ->
            if (frame < 6) {
              MovingFootage.textureAt(x - MovingFootage.PAN * frame, y)
            } else {
              MovingFootage.textureAt(900 - y * 3, x * 2)
            }
          },
        )
      val cut = draw.frames(one(footage.sharp, Moves.FULL), Duration.ZERO, 7).last()

      cut shouldBe draw.frames(one(footage.sharp, Moves.STILL), Duration.ZERO, 7).last()
    }

  @Test
  fun `footage that holds still stays sharp`() =
    runBlocking<Unit> {
      val footage =
        MovingFootage(MovingFootage.timesAt(25, 8), picture = { _, x, y -> MovingFootage.textureAt(x, y) })
      assertSame(one(footage.sharp, Moves.FULL), one(footage.sharp, Moves.STILL), Duration.ZERO, 6)
    }

  @Test
  fun `a preview opened anywhere draws the frames a whole read draws`() =
    runBlocking<Unit> {
      val footage = MovingFootage(MovingFootage.timesAt(25, 50))
      val trim = TimeRange(200.milliseconds, 1800.milliseconds)
      listOf(
        one(footage.sharp, Moves.FULL),
        one(footage.sharp, Moves.FULL, trim),
        one(footage.sharp, Moves.FULL, speed = ClipSpeed.Constant(0.5)),
        Composition(listOf(Track(listOf(Clip(footage.sharp), Clip(footage.sharp, trim))))).withLook(Moves.FULL),
      ).forEachIndexed { case, composition ->
        val whole = draw.frames(composition, Duration.ZERO, 34)
        listOf(1, 9, 20, 30).forEach { slot ->
          val opened = draw.frames(composition, 40.milliseconds * slot, 4)
          opened.forEachIndexed { index, frame ->
            withClue("case $case, $index past slot $slot") {
              frame.contentEquals(whole[slot + index]) shouldBe true
            }
          }
        }
      }
    }

  @Test
  fun `each pass of a loop opens sharp and blurs after`() =
    runBlocking<Unit> {
      val footage = MovingFootage(MovingFootage.timesAt(25, 12))
      val bed = File.createTempFile("bed", ".wav").apply { deleteOnExit() }
      ProcessBuilder(hostFfmpeg, "-y", "-v", "error", "-f", "lavfi", "-i", "sine=d=1.6", bed.path)
        .start()
        .waitFor() shouldBe 0
      val looped = { source: MediaSource, look: EffectSpec ->
        Composition(
          listOf(
            Track(listOf(Clip(source, effects = listOf(look))), looping = true),
            Track(listOf(Clip(MediaSource.ofPath(bed.path))), content = TrackContent.Audio),
          ),
        )
      }

      assertBlurred(
        looped(footage.sharp, Moves.FULL),
        looped(footage.blurred(), Moves.STILL),
        looped(footage.sharp, Moves.STILL),
        Duration.ZERO,
        36,
      )
    }

  @Test
  fun `each side of a dissolve blurs along its own motion`() =
    runBlocking<Unit> {
      val right = MovingFootage(MovingFootage.timesAt(25, 25))
      val down =
        MovingFootage(
          MovingFootage.timesAt(25, 25),
          picture = { frame, x, y -> MovingFootage.textureAt(x + 300, y - 4 * frame) },
        )
      val dissolved = { first: MediaSource, second: MediaSource, look: EffectSpec ->
        Composition(
          listOf(
            Track(
              listOf(
                Clip(first, effects = listOf(look)),
                Clip(
                  second,
                  effects = listOf(look),
                  transitionIn = Transition(TransitionKind.Dissolve, 400.milliseconds),
                ),
              ),
            ),
          ),
        )
      }

      assertBlurred(
        dissolved(right.sharp, down.sharp, Moves.FULL),
        dissolved(right.blurred(), down.blurred(), Moves.STILL),
        dissolved(right.sharp, down.sharp, Moves.STILL),
        Duration.ZERO,
        36,
      )
    }

  @Test
  fun `a tape over the whole composition blurs its clips alone`() =
    runBlocking<Unit> {
      val footage = MovingFootage(MovingFootage.timesAt(25, 12))
      val solid = MediaSource.Solid(ArgbColor(0xFF335577), 400.milliseconds)
      val whole = { source: MediaSource, look: EffectSpec ->
        Composition(listOf(Track(listOf(Clip(source), Clip(solid), Clip(source)))), listOf(look))
      }

      assertBlurred(
        whole(footage.sharp, Moves.FULL),
        whole(footage.blurred(), Moves.STILL),
        whole(footage.sharp, Moves.STILL),
        Duration.ZERO,
        32,
      )
    }

  @Test
  fun `a layer blurs along its own motion`() =
    runBlocking<Unit> {
      val under = MovingFootage(MovingFootage.timesAt(25, 12))
      val over =
        MovingFootage(
          MovingFootage.timesAt(25, 12),
          picture = { frame, x, y -> MovingFootage.textureAt(x + 500 + 8 * frame, y) },
        )
      val layered = { below: MediaSource, above: MediaSource, look: EffectSpec ->
        Composition(
          listOf(
            Track(listOf(Clip(below, effects = listOf(look)))),
            Track(
              listOf(Clip(above, effects = listOf(look))),
              placement = LayerPlacement(NormalizedRect(0.5f, 0.5f, 1f, 1f)),
            ),
          ),
        )
      }

      assertBlurred(
        layered(under.sharp, over.sharp, Moves.FULL),
        layered(under.blurred(), over.blurred(), Moves.STILL),
        layered(under.sharp, over.sharp, Moves.STILL),
        Duration.ZERO,
        8,
      )
    }

  @Test
  fun `an export blurs the frames a preview does`() =
    runBlocking<Unit> {
      val footage = MovingFootage(MovingFootage.timesAt(25, 25))
      val slots = listOf(0, 6, 15)
      val exported = draw.exportedFrames(one(footage.sharp, Moves.FULL), slots, ENCODED)
      val wanted = draw.exportedFrames(one(footage.blurred(), Moves.STILL), slots, ENCODED)
      val sharp = draw.exportedFrames(one(footage.sharp, Moves.STILL), slots, ENCODED)

      listOf(1, 2).forEach { index ->
        val near = meanDifference(exported[index], wanted[index])
        (near * 3) shouldBeLessThanOrEqual meanDifference(exported[index], sharp[index])
      }
    }

  private suspend fun assertBlurs(
    sharp: MediaSource,
    blurred: MediaSource,
    count: Int,
    trim: TimeRange? = null,
    speed: ClipSpeed = ClipSpeed.Normal,
    moves: Moves = Moves.FULL,
  ): List<ByteArray> =
    assertBlurred(
      one(sharp, moves, trim, speed),
      one(blurred, Moves.STILL, trim, speed),
      one(sharp, Moves.STILL, trim, speed),
      Duration.ZERO,
      count,
    )

  private suspend fun assertBlurred(
    moving: Composition,
    wanted: Composition,
    sharp: Composition,
    at: Duration,
    count: Int,
  ): List<ByteArray> {
    val drawn = draw.frames(moving, at, count)
    val expected = draw.frames(wanted, at, count)
    drawn.forEachIndexed { slot, frame ->
      withClue("slot $slot") { worstDifference(frame, expected[slot]) shouldBeLessThanOrEqual TOLERANCE }
    }
    val unblurred = draw.frames(sharp, at, count)
    drawn.indices.maxOf { worstDifference(drawn[it], unblurred[it]) } shouldBeGreaterThan TELLING
    return drawn
  }

  private suspend fun assertSame(
    one: Composition,
    other: Composition,
    at: Duration,
    count: Int,
  ) {
    val expected = draw.frames(other, at, count)
    draw.frames(one, at, count).forEachIndexed { slot, frame ->
      withClue("slot $slot") { frame.contentEquals(expected[slot]) shouldBe true }
    }
  }

  private fun one(
    source: MediaSource,
    look: EffectSpec,
    trim: TimeRange? = null,
    speed: ClipSpeed = ClipSpeed.Normal,
  ) = draw.composition(listOf(Clip(source, trim = trim, speed = speed, effects = listOf(look))))

  private fun Composition.withLook(look: EffectSpec) = Composition(tracks, listOf(look))

  private fun worstDifference(
    one: ByteArray,
    other: ByteArray,
  ): Int = one.indices.maxOf { abs((one[it].toInt() and BYTE) - (other[it].toInt() and BYTE)) }

  private fun meanDifference(
    one: ByteArray,
    other: ByteArray,
  ): Int =
    (
      one.indices.sumOf { abs((one[it].toInt() and BYTE) - (other[it].toInt() and BYTE)).toLong() } * HUNDREDTHS /
        one.size
    ).toInt()

  private companion object {
    const val TOLERANCE = 3
    const val TELLING = 12
    const val HUNDREDTHS = 100
    val ENCODED = ExportSpec(videoRate = VideoRate.Fixed(Bitrate.mbps(40)))
  }
}
