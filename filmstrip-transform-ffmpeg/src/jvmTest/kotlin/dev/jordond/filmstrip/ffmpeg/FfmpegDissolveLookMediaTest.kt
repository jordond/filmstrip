package dev.jordond.filmstrip.ffmpeg

import dev.jordond.filmstrip.ExperimentalFilmstripApi
import dev.jordond.filmstrip.edit.Clip
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.Track
import dev.jordond.filmstrip.edit.Transition
import dev.jordond.filmstrip.edit.TransitionKind
import dev.jordond.filmstrip.edit.outputSlotTime
import dev.jordond.filmstrip.effect.EffectSpec
import dev.jordond.filmstrip.effects.filters.film.Film
import dev.jordond.filmstrip.ffmpeg.support.FILTER_RATE
import dev.jordond.filmstrip.ffmpeg.support.FilterFrames
import dev.jordond.filmstrip.ffmpeg.support.OPAQUE_BLACK
import dev.jordond.filmstrip.ffmpeg.support.PLANES_BYTES_PER_TWO_PIXELS
import dev.jordond.filmstrip.ffmpeg.support.formPlanes
import dev.jordond.filmstrip.geometry.Fill
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.transform.internal.dissolvedCode
import dev.jordond.filmstrip.transform.internal.transitionProgressAt
import io.kotest.assertions.withClue
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.time.Duration.Companion.milliseconds

@OptIn(ExperimentalFilmstripApi::class)
class FfmpegDissolveLookMediaTest {
  private val draw = FilterFrames()
  private val dissolve = Transition(TransitionKind.Dissolve, WINDOW)

  @Test
  fun `a live film look on both clips draws on both lanes and mixes their own frames`() =
    runBlocking<Unit> {
      val outgoing = draw.clipOf(WIDTH, HEIGHT, ::red, listOf(Film()))
      val incoming = draw.clipOf(WIDTH, HEIGHT, ::cyan, listOf(Film()))
      val plain = draw.clipOf(WIDTH, HEIGHT, ::cyan)
      val dissolved = composition(listOf(outgoing, incoming.withTransitionIn(dissolve)))
      val count = (WINDOW_LAST + 2).toInt()

      val live = draw.formPlanes(dissolved, count, live = true)
      val drawn = draw.formPlanes(dissolved, count, live = false)
      val differing = drawn.indices.count { drawn[it] != live[it] }
      withClue(
        "$differing of ${drawn.size} samples differ between the live and the drawn form",
      ) { differing shouldBe 0 }

      val ownOutgoing = draw.formPlanes(composition(listOf(outgoing)), OUTGOING_SLOTS, live = true)
      val ownIncoming = draw.formPlanes(composition(listOf(incoming), start = WINDOW_START), count, live = true)
      val plainIncoming = draw.formPlanes(composition(listOf(plain), start = WINDOW_START), count, live = false)
      withClue("the look drew nothing on the incoming clip") {
        frameOf(ownIncoming, MIDDLE).contentEquals(frameOf(plainIncoming, MIDDLE)) shouldBe false
      }
      (WINDOW_START - 1..WINDOW_LAST + 1).forEach { slot -> assertSharedMix(live, ownOutgoing, ownIncoming, slot) }
    }

  private fun assertSharedMix(
    mixed: ByteArray,
    ownOutgoing: ByteArray,
    ownIncoming: ByteArray,
    slot: Long,
  ) {
    val progress =
      when {
        slot < WINDOW_START -> 0.0
        slot > WINDOW_LAST -> 1.0
        else -> transitionProgressAt(slot, WINDOW_START..WINDOW_LAST, dissolve.easing)
      }
    val shown = frameOf(mixed, slot)
    val to = frameOf(ownIncoming, slot)
    val from = if (slot > WINDOW_LAST) to else frameOf(ownOutgoing, slot)
    val misses =
      shown.indices.filter { index ->
        val expected = dissolvedCode(from[index].toInt() and BYTE, to[index].toInt() and BYTE, progress)
        (shown[index].toInt() and BYTE) != expected
      }
    val detail =
      misses.take(4).map {
        "$it: ${shown[it].toInt() and BYTE} from ${from[it].toInt() and BYTE} to ${to[it].toInt() and BYTE}"
      }
    withClue("slot $slot at $progress missed the shared mix at ${misses.size} samples $detail") {
      misses.size shouldBe 0
    }
  }

  private fun composition(
    clips: List<Clip>,
    effects: List<EffectSpec> = emptyList(),
    start: Long = 0,
  ): Composition =
    Composition(
      listOf(Track(clips, start = outputSlotTime(start, FrameRate.of(FILTER_RATE)))),
      effects,
      fill = Fill.Solid(OPAQUE_BLACK),
    )

  private fun frameOf(
    planes: ByteArray,
    slot: Long,
  ): ByteArray {
    val bytes = WIDTH * HEIGHT * PLANES_BYTES_PER_TWO_PIXELS / 2
    return planes.copyOfRange(slot.toInt() * bytes, (slot.toInt() + 1) * bytes)
  }

  private fun red(fraction: Double): DoubleArray = doubleArrayOf(0.8, 0.2 + 0.4 * fraction, 0.2)

  private fun cyan(fraction: Double): DoubleArray = doubleArrayOf(0.2, 0.7, 0.8 - 0.4 * fraction)

  private companion object {
    const val WIDTH = 160
    const val HEIGHT = 90
    const val BYTE = 0xFF
    val WINDOW = 400.milliseconds
    val WINDOW_START = 2L * FILTER_RATE - WINDOW.inWholeMilliseconds * FILTER_RATE / 1000
    val WINDOW_LAST = 2L * FILTER_RATE - 1
    val MIDDLE = (WINDOW_START + WINDOW_LAST) / 2
    val OUTGOING_SLOTS = (WINDOW_LAST + 1).toInt()
  }
}
