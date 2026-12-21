package dev.jordond.filmstrip.webcodecs

import dev.jordond.filmstrip.InternalFilmstripApi
import dev.jordond.filmstrip.codec.AudioCodec
import dev.jordond.filmstrip.codec.VideoCodec
import dev.jordond.filmstrip.edit.AudioSpec
import dev.jordond.filmstrip.edit.Clip
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.Track
import dev.jordond.filmstrip.effect.Degradation
import dev.jordond.filmstrip.effect.DegradationReason
import dev.jordond.filmstrip.effects.overlay.StillRaster
import dev.jordond.filmstrip.effects.overlay.stillRaster
import dev.jordond.filmstrip.export.AdjustmentKind
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.ImageSource
import dev.jordond.filmstrip.media.MediaSink
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.picture.PictureOrientation
import dev.jordond.filmstrip.picture.pictureOrientationOf
import dev.jordond.filmstrip.test.OrientedPictures
import dev.jordond.filmstrip.transform.internal.ResolveResult
import dev.jordond.filmstrip.webcodecs.internal.BrowserPipeline
import dev.jordond.filmstrip.webcodecs.internal.SourceCache
import dev.jordond.filmstrip.webcodecs.internal.preview.BrowserPreview
import io.kotest.assertions.withClue
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

@OptIn(InternalFilmstripApi::class)
class BrowserStillMediaTest {
  @Test
  fun aStillShowsUprightAtEveryExifTag() =
    runTest {
      for (exif in 1..EXIF_TAGS) {
        val orientation = PictureOrientation.ofExif(exif)
        val composition = Composition(listOf(Track(listOf(Clip(still(exif))))), audio = AudioSpec.Remove)

        val frame = decodeFrames(outputOf(exportOf(composition, MediaSink.Uri(""), SPEC))).last()

        withClue("tag $exif") { assertUpright(orientation, frame) }
      }
    }

  @Test
  fun aStillThePageShrinksShowsUprightAtEveryExifTagAndReportsTheClamp() =
    runTest {
      for (exif in 1..EXIF_TAGS) {
        val orientation = PictureOrientation.ofExif(exif)

        val (limits, frame) = shrunkFrame(still(exif))

        withClue("tag $exif") {
          limits.single().reason shouldBe DegradationReason.ResolutionClamped
          assertUpright(orientation, frame, skipMarker = true)
        }
      }
    }

  @Test
  fun aJpegStillThePageShrinksShowsUprightAtEveryExifTagAndReportsTheClamp() =
    runTest {
      for (orientation in PictureOrientation.entries) {
        val bytes = OrientedPictures.taggedJpeg(StillExifFixtures.JPEG, orientation.exif)

        val (limits, frame) =
          shrunkFrame(
            MediaSource.Image(ImageSource.ofBytes(bytes), STILL_LENGTH),
            HALF_TEXTURE_SIDE,
          )

        withClue("tag ${orientation.exif}") {
          limits.single().reason shouldBe DegradationReason.ResolutionClamped
          assertUpright(orientation, frame, stored = StillExifFixtures.SIZE)
        }
      }
    }

  @Test
  fun anAvifStillThePageShrinksShowsUprightAtEveryHeifOrientationAndReportsTheClamp() =
    runTest {
      for (orientation in PictureOrientation.entries) {
        val bytes = heifTagged(StillExifFixtures.AVIF, orientation)

        val (limits, frame) =
          shrunkFrame(
            MediaSource.Image(ImageSource.ofBytes(bytes), STILL_LENGTH),
            HALF_TEXTURE_SIDE,
          )

        withClue("$orientation") {
          limits.single().reason shouldBe DegradationReason.ResolutionClamped
          assertUpright(orientation, frame, stored = StillExifFixtures.SIZE)
        }
      }
    }

  @Test
  fun aPreviewOfAStillThePageShrinksReportsTheClamp() =
    runTest {
      val composition = Composition(listOf(Track(listOf(Clip(still(1))))), audio = AudioSpec.Remove)
      val render = renderOf(composition, NO_AUDIO_SPEC, textureSide = SMALL_TEXTURE_SIDE)
      val resolved =
        engine()
          .resolve(
            composition,
            NO_AUDIO_SPEC,
          ).shouldBeInstanceOf<ResolveResult.Resolved>()
          .composition
      val preview = BrowserPreview(resolved, render)
      try {
        preview.frameAt(Duration.ZERO).shouldNotBeNull()

        preview.stillAdjustments.single().kind shouldBe AdjustmentKind.EffectApproximated
      } finally {
        preview.release()
      }
    }

  @Test
  fun aSecondStillAfterTheFirstShowsItsOwnOrientation() =
    runTest {
      val composition =
        Composition(listOf(Track(listOf(Clip(still(1)), Clip(still(3))))), audio = AudioSpec.Remove)

      val frames = decodeFrames(outputOf(exportOf(composition, MediaSink.Uri(""), SPEC)))

      withClue("first still") { assertUpright(PictureOrientation.Normal, frames.first()) }
      withClue("second still") { assertUpright(PictureOrientation.ofExif(3), frames.last()) }
    }

  @Test
  fun aJpegStillShowsUprightAtEveryExifTag() =
    runTest {
      for (orientation in PictureOrientation.entries) {
        val bytes = OrientedPictures.taggedJpeg(StillExifFixtures.JPEG, orientation.exif)

        val frame = exportedFrame(bytes)

        withClue("tag ${orientation.exif}") { assertUpright(orientation, frame, stored = StillExifFixtures.SIZE) }
      }
    }

  @Test
  fun anAvifStillShowsUprightAtEveryHeifOrientation() =
    runTest {
      for (orientation in PictureOrientation.entries) {
        val bytes = heifTagged(StillExifFixtures.AVIF, orientation)

        val frame = exportedFrame(bytes)

        withClue("$orientation") { assertUpright(orientation, frame, stored = StillExifFixtures.SIZE) }
      }
    }

  @Test
  fun aHeicStillShowsUprightAtEveryHeifOrientationWhereTheBrowserDecodesHeic() =
    runTest {
      val decodes = stillRaster(ImageSource.ofBytes(StillExifFixtures.HEIC), TEXTURE_SIDE) is StillRaster.Drawn
      if (!decodes) return@runTest
      for (orientation in PictureOrientation.entries) {
        val bytes = heifTagged(StillExifFixtures.HEIC, orientation)

        val frame = exportedFrame(bytes)

        withClue("$orientation") { assertUpright(orientation, frame, stored = StillExifFixtures.SIZE) }
      }
    }

  private suspend fun shrunkFrame(
    still: MediaSource.Image,
    side: Int = SMALL_TEXTURE_SIDE,
  ): Pair<List<Degradation>, OutputFrame> {
    val composition = Composition(listOf(Track(listOf(Clip(still)))), audio = AudioSpec.Remove)
    val render = renderOf(composition, NO_AUDIO_SPEC, textureSide = side)
    val sources = SourceCache()
    val result =
      try {
        BrowserPipeline(render, sources).run { _, _ -> }
      } finally {
        sources.close()
      }
    return result.limits to decodeFrames(MediaSource.Uri(result.file.objectUrl())).last()
  }

  private suspend fun exportedFrame(bytes: ByteArray): OutputFrame {
    val still = MediaSource.Image(ImageSource.ofBytes(bytes), STILL_LENGTH)
    val composition = Composition(listOf(Track(listOf(Clip(still)))), audio = AudioSpec.Remove)
    return decodeFrames(outputOf(exportOf(composition, MediaSink.Uri(""), SPEC))).last()
  }

  private fun heifTagged(
    heif: ByteArray,
    orientation: PictureOrientation,
  ): ByteArray {
    if (orientation == PictureOrientation.Normal) return OrientedPictures.taggedHeif(heif, 0, null)
    for (turns in listOf(null, 0, 1, 2, 3)) {
      for (axis in listOf(null, 0, 1)) {
        if (turns == null && axis == null) continue
        val tagged = OrientedPictures.taggedHeif(heif, turns, axis)
        if (pictureOrientationOf(tagged) == orientation) return tagged
      }
    }
    error("no irot and imir fold into $orientation")
  }

  private fun assertUpright(
    orientation: PictureOrientation,
    frame: OutputFrame,
    skipMarker: Boolean = false,
    stored: Size = OrientedPictures.SIZE,
  ) {
    val shown = orientation.orientedSize(stored)
    for (fy in listOf(QUARTER, THREE_QUARTERS)) {
      for (fx in listOf(QUARTER, THREE_QUARTERS)) {
        val x = (fx * shown.width).toInt()
        val y = (fy * shown.height).toInt()
        val source = orientation.sourceOf(x, y, shown)
        val quadrant =
          (if (source.y >= stored.height / 2) 2 else 0) +
            (if (source.x >= stored.width / 2) 1 else 0)
        if (skipMarker && quadrant == 0) continue
        val argb = OrientedPictures.QUADRANTS[quadrant]
        assertReads(
          Rgb((argb shr 16) and 0xFF, (argb shr 8) and 0xFF, argb and 0xFF),
          frame.at(fx, fy),
          "($fx, $fy)",
          Rgb.DEFAULT_TOLERANCE.toFloat(),
        )
      }
    }
  }

  private fun still(exif: Int): MediaSource.Image {
    val bytes = if (exif == 1) OrientedPictures.png() else OrientedPictures.taggedPng(OrientedPictures.png(), exif)
    return MediaSource.Image(ImageSource.ofBytes(bytes), STILL_LENGTH)
  }

  private companion object {
    const val EXIF_TAGS = 8
    const val QUARTER = 0.25
    const val THREE_QUARTERS = 0.75
    const val HEIGHT = 128
    const val SMALL_TEXTURE_SIDE = 5
    const val HALF_TEXTURE_SIDE = 24
    const val TEXTURE_SIDE = 4096
    val STILL_LENGTH = 500.milliseconds
    val NO_AUDIO_SPEC = ExportSpec(heightPx = HEIGHT, videoCodec = VideoCodec.H264, audioCodec = AudioCodec.None)
    val SPEC = ExportSpec(heightPx = HEIGHT, videoCodec = VideoCodec.H264)
  }
}
