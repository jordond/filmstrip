@file:OptIn(ExperimentalWasmJsInterop::class)

package dev.jordond.filmstrip.webcodecs

import dev.jordond.filmstrip.ExperimentalFilmstripApi
import dev.jordond.filmstrip.edit.AudioSpec
import dev.jordond.filmstrip.edit.Clip
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.Track
import dev.jordond.filmstrip.edit.Transition
import dev.jordond.filmstrip.edit.TransitionKind
import dev.jordond.filmstrip.geometry.Fill
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.test.encodesHdr
import dev.jordond.filmstrip.transform.internal.videoSlots
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.test.runTest
import kotlin.js.ExperimentalWasmJsInterop
import kotlin.test.Test

@OptIn(ExperimentalFilmstripApi::class)
class BrowserDissolveSourceMediaTest : BrowserDissolveExportCase() {
  @Test
  fun twoSourcesWithAlphaDissolveOverTheFill() =
    runTest {
      val fade = Transition(TransitionKind.Dissolve, WINDOW)
      val composition =
        Composition(
          tracks =
            listOf(
              Track(
                listOf(
                  Clip(MediaSource.ofBytes(alphaWebm(ALPHA_A))),
                  Clip(MediaSource.ofBytes(alphaWebm(ALPHA_B))).withTransitionIn(fade),
                ),
              ),
            ),
          audio = AudioSpec.Remove,
          fill = Fill.Solid(FILL),
        )
      val run = runOf(composition, decodeSources = false)

      run.frames.size.toLong() shouldBe run.plan.videoSlots
      run.assertWindowAgainstPureSlots(into = 1, k = MIDDLE_OF_FIVE, where = "the alpha window")
    }

  @Test
  fun twoHdrSourcesDecodedInSoftwareDissolveOnAToneMappedPlan() =
    runTest {
      if (!webCodecsFilmstrip().encodesHdr()) return@runTest

      val fade = Transition(TransitionKind.Dissolve, WINDOW)
      val composition =
        Composition(
          tracks =
            listOf(
              Track(
                listOf(
                  Clip(MediaSource.ofBytes(hdrSource(HDR_A))),
                  Clip(MediaSource.ofBytes(hdrSource(HDR_B))).withTransitionIn(fade),
                ),
              ),
            ),
          audio = AudioSpec.Remove,
        )
      val run = runOf(composition, TONE_MAP, decodeSources = false)

      run.frames.size.toLong() shouldBe run.plan.videoSlots
      run.assertWindowAgainstPureSlots(into = 1, k = MIDDLE_OF_FIVE, where = "the tone mapped window")
    }
}
