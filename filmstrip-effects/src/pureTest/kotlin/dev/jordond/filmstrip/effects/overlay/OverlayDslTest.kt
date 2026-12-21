package dev.jordond.filmstrip.effects.overlay

import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.edit.compositionOf
import dev.jordond.filmstrip.edit.effectsOf
import dev.jordond.filmstrip.geometry.Anchor
import dev.jordond.filmstrip.geometry.Corner
import dev.jordond.filmstrip.media.FramePlays
import dev.jordond.filmstrip.media.ImageSource
import dev.jordond.filmstrip.media.MediaSource
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlin.test.Test
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class OverlayDslTest {
  @Test
  fun anImageOverlayAtARangeIsTheOverlayVisibleDuringThatRange() {
    val logo = ImageSource.Path("/fixtures/logo.png")

    val ranged =
      effectsOf {
        imageOverlay(
          logo,
          Corner.TopEnd,
          visibleDuring = 1.seconds..<3.seconds,
          opacity = 0.5f,
        )
      }
    val timed =
      effectsOf {
        imageOverlay(
          logo,
          Corner.TopEnd,
          opacity = 0.5f,
          visibleDuring = TimeRange.of(1.seconds, 3.seconds),
        )
      }

    ranged shouldBe timed
  }

  @Test
  fun aTextOverlayOverAHalfOpenRangeIsVisibleDuringThatRange() {
    val ranged = effectsOf { textOverlay("Hello", visibleDuring = 2.seconds..<5.seconds) }

    ranged.single().shouldBeInstanceOf<TextOverlay>().visibleDuring shouldBe TimeRange(2.seconds, 5.seconds)
  }

  @Test
  fun anImageOverlayCentredOnAPointOverARangeIsCenteredAndVisibleDuringIt() {
    val logo = ImageSource.Path("/fixtures/logo.png")
    val point = Anchor(0.3f, 0.6f)

    val overlay =
      effectsOf { imageOverlay(logo, center = point, visibleDuring = 2.seconds..<5.seconds) }
        .single()
        .shouldBeInstanceOf<ImageOverlay>()

    overlay.position shouldBe OverlayPosition.Centered(point)
    overlay.visibleDuring shouldBe TimeRange(2.seconds, 5.seconds)
  }

  @Test
  fun bothImageOverlayOverloadsBuildTheSameSpecForASheet() {
    val sheet = ImageSource.Path("/fixtures/sheet.png")
    val flipbook = SpriteSheet(4, 3, 100.milliseconds, frameCount = 10, plays = FramePlays.Times(2))

    val ranged =
      effectsOf {
        imageOverlay(
          sheet,
          Corner.TopEnd,
          visibleDuring = 1.seconds..<3.seconds,
          sheet = flipbook,
        )
      }
    val timed =
      effectsOf {
        imageOverlay(
          sheet,
          Corner.TopEnd,
          visibleDuring = TimeRange.of(1.seconds, 3.seconds),
          sheet = flipbook,
        )
      }
    val direct =
      listOf(ImageOverlay(sheet, Corner.TopEnd, visibleDuring = TimeRange.of(1.seconds, 3.seconds), sheet = flipbook))

    ranged shouldBe timed
    timed shouldBe direct
    ranged.single().shouldBeInstanceOf<ImageOverlay>().sheet shouldBe flipbook
  }

  @Test
  fun aFadeInOnlyInsideEffectsGoesToTheOverlayAndAFadeOutOutsideGoesToTheClip() {
    val composition =
      compositionOf {
        clip(MediaSource.ofPath("a.mp4")) {
          effects {
            textOverlay("x", animation = fade(inDuration = 1.seconds))
          }
          fadeOut(2.seconds)
        }
      }

    val clip =
      composition.tracks
        .single()
        .clips
        .single()
    clip.effects
      .single()
      .shouldBeInstanceOf<TextOverlay>()
      .animation shouldBe fade(inDuration = 1.seconds)
    clip.fadeOut shouldBe 2.seconds
  }
}
