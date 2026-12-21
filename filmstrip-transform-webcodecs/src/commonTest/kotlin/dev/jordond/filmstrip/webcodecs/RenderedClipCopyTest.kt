package dev.jordond.filmstrip.webcodecs

import dev.jordond.filmstrip.ExperimentalFilmstripApi
import dev.jordond.filmstrip.edit.AudioSpec
import dev.jordond.filmstrip.edit.Clip
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.Track
import dev.jordond.filmstrip.edit.Transition
import dev.jordond.filmstrip.edit.TransitionKind
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.picture.PictureOrientation
import dev.jordond.filmstrip.webcodecs.BrowserPlanSupport.FILLER
import dev.jordond.filmstrip.webcodecs.BrowserPlanSupport.SOURCE
import dev.jordond.filmstrip.webcodecs.BrowserPlanSupport.infoOf
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeSameInstanceAs
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.time.Duration.Companion.milliseconds

@OptIn(ExperimentalFilmstripApi::class)
class RenderedClipCopyTest {
  @Test
  fun aClipTurnedUprightKeepsEveryOtherField() =
    runTest {
      val joined = Clip(FILLER).withTransitionIn(Transition(TransitionKind.Dissolve, 400.milliseconds))
      val edit = Composition(listOf(Track(listOf(Clip(SOURCE), joined))), audio = AudioSpec.Remove)
      val clip = transitionLoweringOf(edit, mapOf(SOURCE to infoOf(FRAME), FILLER to infoOf(FRAME))).render.clips[1]

      val turned = clip.orientedAs(PictureOrientation.Rotate90)

      turned.orientation shouldBe PictureOrientation.Rotate90
      turned.source shouldBeSameInstanceAs clip.source
      turned.trimStart shouldBe clip.trimStart
      turned.trimEndUs shouldBe clip.trimEndUs
      turned.firstSlot shouldBe clip.firstSlot
      turned.quadHalfW shouldBe clip.quadHalfW
      turned.quadHalfH shouldBe clip.quadHalfH
      turned.coverHalfW shouldBe clip.coverHalfW
      turned.coverHalfH shouldBe clip.coverHalfH
      turned.hasBars shouldBe clip.hasBars
      turned.matrix shouldBeSameInstanceAs clip.matrix
      turned.levels shouldBeSameInstanceAs clip.levels
      turned.cornersTested shouldBe clip.cornersTested
      turned.overlayMatrix shouldBeSameInstanceAs clip.overlayMatrix
      turned.colorMatrix shouldBeSameInstanceAs clip.colorMatrix
      turned.compositionColorMatrix shouldBeSameInstanceAs clip.compositionColorMatrix
      turned.frames shouldBe clip.frames
      turned.heldFrames shouldBe clip.heldFrames
      turned.overlays shouldBeSameInstanceAs clip.overlays
      turned.toneMapFrom shouldBe clip.toneMapFrom
      turned.passStage shouldBeSameInstanceAs clip.passStage
      turned.passesUnderFill shouldBeSameInstanceAs clip.passesUnderFill
      turned.speed shouldBeSameInstanceAs clip.speed
      turned.frameRate shouldBe clip.frameRate
      turned.transitionIn shouldBeSameInstanceAs clip.transitionIn
      turned.transitionOut shouldBeSameInstanceAs clip.transitionOut
      turned.spanStart shouldBe clip.spanStart
      turned.audioTrack shouldBeSameInstanceAs clip.audioTrack
      turned.runStart shouldBe clip.runStart
      turned.readStartUs shouldBe clip.readStartUs
    }

  @Test
  fun aClipAlreadyInThatOrientationIsNotCopied() =
    runTest {
      val edit = Composition(listOf(Track(listOf(Clip(SOURCE)))), audio = AudioSpec.Remove)
      val clip = transitionLoweringOf(edit, mapOf(SOURCE to infoOf(FRAME))).render.clips.single()

      clip.orientedAs(clip.orientation) shouldBeSameInstanceAs clip
    }

  private companion object {
    val FRAME = Size(1280, 720)
  }
}
