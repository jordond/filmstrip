package dev.jordond.filmstrip.ffmpeg

import dev.jordond.filmstrip.effects.geometry.KenBurns
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.ffmpeg.support.FilterFrames
import dev.jordond.filmstrip.ffmpeg.support.rampAt
import dev.jordond.filmstrip.geometry.NormalizedRect
import dev.jordond.filmstrip.geometry.Size
import io.kotest.matchers.doubles.shouldBeGreaterThan
import kotlinx.coroutines.runBlocking
import kotlin.system.measureTimeMillis
import kotlin.test.Test

class FfmpegKenBurnsCostMeasureTest {
  private val draw = FilterFrames()

  @Test
  fun `a pan costs a measured share of an export at 1080p and 4K`() =
    runBlocking<Unit> {
      val results =
        listOf(Size(1920, 1080), Size(3840, 2160)).map { size ->
          val plain = framesPerSecond(size, emptyList())
          val panned = framesPerSecond(size, listOf(PAN))
          println("KENBURNS COST at ${size.width}x${size.height}: no pan $plain fps, pan $panned fps")
          panned
        }

      results.forEach { it shouldBeGreaterThan 0.0 }
    }

  private suspend fun framesPerSecond(
    size: Size,
    effects: List<KenBurns>,
  ): Double {
    val clip = draw.clipOf(size.width, size.height, ::rampAt, effects, rate = "$RATE", seconds = SECONDS)
    val composition = draw.composition(listOf(clip))
    val spent = measureTimeMillis { draw.exportedFrames(composition, listOf(0), ExportSpec()) }
    return SECONDS * RATE / (spent / MILLIS)
  }

  private companion object {
    val PAN = KenBurns(NormalizedRect.Full, NormalizedRect(0.2f, 0.2f, 0.8f, 0.8f))
    const val SECONDS = 5
    const val RATE = 24
    const val MILLIS = 1000.0
  }
}
