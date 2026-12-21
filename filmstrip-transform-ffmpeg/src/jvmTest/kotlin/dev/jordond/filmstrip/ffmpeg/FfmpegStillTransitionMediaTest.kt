package dev.jordond.filmstrip.ffmpeg

import dev.jordond.filmstrip.ExperimentalFilmstripApi
import dev.jordond.filmstrip.color.ArgbColor
import dev.jordond.filmstrip.edit.TransitionKind
import dev.jordond.filmstrip.edit.compositionOf
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.ffmpeg.support.ExportConstants.TIMEOUT
import dev.jordond.filmstrip.ffmpeg.support.FfmpegExportFixture
import dev.jordond.filmstrip.ffmpeg.support.Probe
import dev.jordond.filmstrip.ffmpeg.support.StillPictures
import dev.jordond.filmstrip.ffmpeg.support.assertCodesNear
import dev.jordond.filmstrip.ffmpeg.support.authoredCodes
import dev.jordond.filmstrip.ffmpeg.support.flatClip
import dev.jordond.filmstrip.ffmpeg.support.mixedCodes
import dev.jordond.filmstrip.ffmpeg.support.writtenFrames
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.test.everyTransitionKind
import dev.jordond.filmstrip.transform.internal.transitionProgressAt
import io.kotest.assertions.withClue
import io.kotest.matchers.nulls.shouldNotBeNull
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalFilmstripApi::class)
class FfmpegStillTransitionMediaTest {
  private val fixture = FfmpegExportFixture()
  private val spec = ExportSpec().withFrameRate(FrameRate.of(RATE))

  private fun still() = StillPictures.source(StillPictures.flat(ORANGE, SIZE), 1.seconds)

  private fun video(): MediaSource = MediaSource.ofPath(flatClip(CYAN, 1.seconds, SIZE, RATE).absolutePath)

  @Test
  fun `a still dissolves into a video and a video into a still at the share the window gives`() =
    runTest(timeout = TIMEOUT) {
      if (!fixture.available()) return@runTest
      val picture = still()
      val footage = video()
      for (stillFirst in listOf(true, false)) {
        val composition =
          compositionOf {
            if (stillFirst) {
              clip(picture)
              clip(footage) { transitionIn(TransitionKind.Dissolve, WINDOW) }
            } else {
              clip(footage)
              clip(picture) { transitionIn(TransitionKind.Dissolve, WINDOW) }
            }
          }
        val sources = listOf(picture, footage)
        val window =
          fixture
            .plannedLowering(composition, spec, sources)
            .export.composition
            .shouldNotBeNull()
            .tracks
            .first()
            .clips
            .mapNotNull { it.transitionIn }
            .single()
        val frames = fixture.writtenFrames(fixture.plannedRun(composition, spec))
        val probe = Probe(frames.size.width / 2, frames.size.height / 2)
        val outgoing = frames.codesAt(window.slots.first.toInt() - 1, probe)
        val incoming = frames.codesAt(window.slots.last.toInt() + 1, probe)

        withClue("still first $stillFirst") {
          assertCodesNear(outgoing, authoredCodes(if (stillFirst) ORANGE else CYAN), LOOSE, "before")
          assertCodesNear(incoming, authoredCodes(if (stillFirst) CYAN else ORANGE), LOOSE, "after")
          val middle = ((window.slots.first + window.slots.last) / 2).toInt()
          val share = transitionProgressAt(middle.toLong(), window.slots, window.easing)
          assertCodesNear(frames.codesAt(middle, probe), mixedCodes(outgoing, incoming, share), TOLERANCE, "middle")
        }
      }
    }

  @Test
  fun `every transition kind runs between a still and a video and keeps both ends pure`() =
    runTest(timeout = TIMEOUT) {
      if (!fixture.available()) return@runTest
      val picture = still()
      val footage = video()
      for (kind in everyTransitionKind) {
        val composition =
          compositionOf {
            clip(picture)
            clip(footage) { transitionIn(kind, WINDOW) }
          }

        val frames = fixture.writtenFrames(fixture.plannedRun(composition, spec))

        val probe = Probe(frames.size.width / 2, frames.size.height / 2)
        withClue("$kind") {
          assertCodesNear(frames.codesAt(0, probe), authoredCodes(ORANGE), TOLERANCE, "start")
          assertCodesNear(frames.codesAt(frames.frames.size - 1, probe), authoredCodes(CYAN), TOLERANCE, "end")
        }
      }
    }

  private companion object {
    const val RATE = 25
    const val TOLERANCE = 3
    const val LOOSE = 16
    val WINDOW = 400.milliseconds
    val SIZE = Size(320, 192)
    val ORANGE = ArgbColor(0xFFE07020.toInt())
    val CYAN = ArgbColor(0xFF20E0E0.toInt())
  }
}
