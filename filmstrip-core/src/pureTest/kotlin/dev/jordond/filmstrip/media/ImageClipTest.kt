package dev.jordond.filmstrip.media

import dev.jordond.filmstrip.edit.Clip
import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.edit.TrackContent
import dev.jordond.filmstrip.edit.compositionOf
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import kotlin.test.Test
import kotlin.time.Duration.Companion.seconds

class ImageClipTest {
  @Test
  fun anImageSourceHoldingTheSameStillAndTheSameLengthIsEqual() {
    val a = MediaSource.Image(ImageSource.ofPath("/photos/beach.jpg"), 5.seconds)
    val b = MediaSource.Image(ImageSource.ofPath("/photos/beach.jpg"), 5.seconds)

    b shouldBe a
    b.hashCode() shouldBe a.hashCode()
  }

  @Test
  fun twoLengthsOfTheSameStillAreTwoSources() {
    val short = MediaSource.Image(ImageSource.ofPath("/photos/beach.jpg"), 2.seconds)
    val long = MediaSource.Image(ImageSource.ofPath("/photos/beach.jpg"), 5.seconds)

    setOf<MediaSource>(short, long).size shouldBe 2
  }

  @Test
  fun anUntrimmedImageClipIsAsLongAsItsSourceSaysWithoutProbing() {
    val clip = Clip(MediaSource.Image(ImageSource.ofPath("/photos/beach.jpg"), 5.seconds))

    clip.duration shouldBe 5.seconds
  }

  @Test
  fun aTrimOnAnImageClipWins() {
    val clip =
      Clip(
        source = MediaSource.Image(ImageSource.ofPath("/photos/beach.jpg"), 5.seconds),
        trim = TimeRange(1.seconds, 3.seconds),
      )

    clip.duration shouldBe 2.seconds
  }

  @Test
  fun anOpenEndedTrimOnAnImageClipRunsToTheEndOfWhatItHolds() {
    val clip =
      Clip(
        source = MediaSource.Image(ImageSource.ofPath("/photos/beach.jpg"), 5.seconds),
        trim = TimeRange.from(1.seconds),
      )

    clip.duration shouldBe 4.seconds
  }

  @Test
  fun aTrimReachingPastAnImageClipStopsWhereTheStillDoes() {
    val clip =
      Clip(
        source = MediaSource.Image(ImageSource.ofPath("/photos/beach.jpg"), 5.seconds),
        trim = TimeRange(1.seconds, 9.seconds),
      )

    clip.duration shouldBe 4.seconds
  }

  @Test
  fun anUntrimmedVideoClipStillNeedsAProbe() {
    val clip = Clip(MediaSource.ofPath("/clips/a.mp4"))

    clip.duration.shouldBeNull()
  }

  @Test
  fun anAllImageCompositionKnowsHowLongItRunsBeforeAnythingIsProbed() {
    val edit =
      compositionOf {
        image(ImageSource.ofPath("/photos/one.jpg"), 3.seconds)
        image(ImageSource.ofPath("/photos/two.jpg"), 4.seconds)
      }

    edit.duration shouldBe 7.seconds
  }

  @Test
  fun theCompositionBuilderWritesAnImageSourceOntoThePrimaryTrack() {
    val edit = compositionOf { image(ImageSource.ofPath("/photos/one.jpg"), 3.seconds) }

    val source = edit.clips.single().source
    source shouldBe MediaSource.Image(ImageSource.ofPath("/photos/one.jpg"), 3.seconds)
  }

  @Test
  fun theImageBuilderTakesTheSameClipBlockEveryOtherClipTakes() {
    val edit =
      compositionOf {
        image(ImageSource.ofPath("/photos/one.jpg"), 5.seconds) { trim(1.seconds, 3.seconds) }
      }

    val clip = edit.clips.single()
    clip.trim shouldBe TimeRange(1.seconds, 3.seconds)
    clip.duration shouldBe 2.seconds
  }

  @Test
  fun theTrackBuilderWritesAnImageSourceOntoItsOwnTrack() {
    val edit =
      compositionOf {
        clip(MediaSource.ofPath("/clips/a.mp4"))
        track(TrackContent.Video) { image(ImageSource.ofPath("/photos/logo.png"), 2.seconds) }
      }

    val overlay =
      edit.tracks
        .last()
        .clips
        .single()
    overlay.source shouldBe MediaSource.Image(ImageSource.ofPath("/photos/logo.png"), 2.seconds)
    overlay.duration shouldBe 2.seconds
  }

  @Test
  fun anImageSourceDescribesItselfByTheStillItNames() {
    val path = MediaSource.Image(ImageSource.ofPath("/photos/beach.jpg"), 5.seconds)
    val bytes = MediaSource.Image(ImageSource.ofBytes(byteArrayOf(1, 2, 3)), 5.seconds)

    path.describe() shouldBe "/photos/beach.jpg"
    bytes.describe() shouldBe "bytes[3]"
  }
}
