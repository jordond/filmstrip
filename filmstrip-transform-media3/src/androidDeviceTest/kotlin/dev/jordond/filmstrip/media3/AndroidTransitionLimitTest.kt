package dev.jordond.filmstrip.media3

import android.graphics.Bitmap
import dev.jordond.filmstrip.CompositionProblem
import dev.jordond.filmstrip.ExperimentalFilmstripApi
import dev.jordond.filmstrip.FilmstripError
import dev.jordond.filmstrip.color.ArgbColor
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.TransitionEdge
import dev.jordond.filmstrip.edit.TransitionKind
import dev.jordond.filmstrip.edit.compositionOf
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.export.Verdict
import dev.jordond.filmstrip.media.ImageSource
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.media3.Media3ExportProbe.Companion.TIMEOUT
import dev.jordond.filmstrip.media3.internal.transition.MEDIA3_ONE_VIDEO_INPUT
import io.kotest.assertions.withClue
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import io.kotest.matchers.types.shouldNotBeInstanceOf
import kotlinx.coroutines.test.runTest
import java.io.File
import kotlin.test.Test
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalFilmstripApi::class)
class AndroidTransitionLimitTest {
  private val probe = Media3ExportProbe()

  @Test
  fun aDissolveBetweenTwoClipsIsRefusedAtPlanTimeForTheOneVideoInput() =
    runTest(timeout = TIMEOUT) {
      val source = MediaSource.ofPath(probe.fixtureFile().path)
      val edit =
        compositionOf {
          clip(source)
          clip(source) { transitionIn(TransitionKind.Dissolve, 400.milliseconds) }
        }

      val verdict = probe.filmstrip.plan(edit, ExportSpec(heightPx = 240)).shouldBeInstanceOf<Verdict.Incapable>()

      val refusal = verdict.reasons.single().shouldBeInstanceOf<FilmstripError.InvalidComposition>()
      refusal.problem shouldBe CompositionProblem.TransitionUnsupported
      refusal.message shouldBe MEDIA3_ONE_VIDEO_INPUT
    }

  @Test
  fun aWipeASlideAndAPushBesideAnOpaqueSolidFoldIntoAColourAndPlan() =
    runTest(timeout = TIMEOUT) {
      val source = MediaSource.ofPath(probe.fixtureFile().path)
      EDGED.forEach { kind ->
        val edit =
          compositionOf {
            clip(source)
            solid(OPAQUE, SOLID_LENGTH) { transitionIn(kind, WINDOW) }
          }

        withClue("$kind beside an opaque solid") {
          probe.filmstrip.plan(edit, ExportSpec(heightPx = 240)).shouldNotBeInstanceOf<Verdict.Incapable>()
        }
      }
    }

  @Test
  fun aWipeASlideAndAPushBesideATranslucentSolidAreRefusedForTheOneVideoInput() =
    runTest(timeout = TIMEOUT) {
      val source = MediaSource.ofPath(probe.fixtureFile().path)
      EDGED.forEach { kind ->
        assertRefused(
          compositionOf {
            clip(source)
            solid(TRANSLUCENT, SOLID_LENGTH) { transitionIn(kind, WINDOW) }
          },
          "$kind beside a translucent solid",
        )
      }
    }

  @Test
  fun aWipeASlideAndAPushBesideAStillAreRefusedForTheOneVideoInput() =
    runTest(timeout = TIMEOUT) {
      val source = MediaSource.ofPath(probe.fixtureFile().path)
      val still = MediaSource.Image(ImageSource.ofPath(stillFile().path), SOLID_LENGTH)
      EDGED.forEach { kind ->
        assertRefused(
          compositionOf {
            clip(source)
            clip(still) { transitionIn(kind, WINDOW) }
          },
          "$kind beside a still",
        )
      }
    }

  private suspend fun assertRefused(
    edit: Composition,
    what: String,
  ) {
    withClue(what) {
      val verdict = probe.filmstrip.plan(edit, ExportSpec(heightPx = 240)).shouldBeInstanceOf<Verdict.Incapable>()
      val refusal = verdict.reasons.single().shouldBeInstanceOf<FilmstripError.InvalidComposition>()
      refusal.problem shouldBe CompositionProblem.TransitionUnsupported
      refusal.message shouldBe MEDIA3_ONE_VIDEO_INPUT
    }
  }

  private fun stillFile(): File {
    val file = File(probe.context.cacheDir, "transition-limit-still.png")
    if (file.exists()) return file
    val bitmap = Bitmap.createBitmap(STILL_SIDE, STILL_SIDE, Bitmap.Config.ARGB_8888)
    bitmap.eraseColor(OPAQUE.argb)
    file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, PNG_QUALITY, it) }
    return file
  }

  private companion object {
    val EDGED =
      listOf(
        TransitionKind.Wipe(TransitionEdge.Start),
        TransitionKind.Slide(TransitionEdge.Bottom),
        TransitionKind.Push(TransitionEdge.End),
      )
    val OPAQUE = ArgbColor(0xFF2060C0.toInt())
    val TRANSLUCENT = ArgbColor(0x802060C0.toInt())
    val WINDOW = 400.milliseconds
    val SOLID_LENGTH = 1.seconds
    const val STILL_SIDE = 64
    const val PNG_QUALITY = 100
  }
}
