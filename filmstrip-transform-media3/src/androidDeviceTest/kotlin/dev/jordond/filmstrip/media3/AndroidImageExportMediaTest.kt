package dev.jordond.filmstrip.media3

import android.graphics.Bitmap
import android.net.Uri
import android.os.Handler
import android.os.HandlerThread
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.EditedMediaItemSequence
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.Transformer
import dev.jordond.filmstrip.edit.Clip
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.edit.Track
import dev.jordond.filmstrip.edit.outputSlotOf
import dev.jordond.filmstrip.edit.outputSlotTime
import dev.jordond.filmstrip.export.ExportPath
import dev.jordond.filmstrip.export.ExportPlan
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media.ImageSource
import dev.jordond.filmstrip.media.MediaInfo
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.media3.Media3ExportProbe.Companion.CLIP
import dev.jordond.filmstrip.media3.Media3ExportProbe.Companion.CLIP_B
import dev.jordond.filmstrip.media3.Media3ExportProbe.Companion.TIMEOUT
import dev.jordond.filmstrip.test.eightBitFrameAt
import dev.jordond.filmstrip.test.writeAtomically
import io.kotest.assertions.withClue
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.test.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import androidx.media3.transformer.Composition as Media3Composition

class AndroidImageExportMediaTest {
  private val probe = Media3ExportProbe()

  @Test
  fun anImageOnlyCompositionIsHeldForTheDurationItDeclares() =
    runTest(timeout = TIMEOUT) {
      val still = stillSource(PHOTO)

      val written = exported(probe.plan(composition(Clip(still)), ExportSpec()))

      written.info.duration shouldBeCloseTo PHOTO
      withClue("an image-only export wrote no video track") { written.info.video.shouldNotBeNull() }
    }

  @Test
  fun anImageOnlyCompositionWritesThePhotoOverTheWholeFrame() =
    runTest(timeout = TIMEOUT) {
      val still = stillSource(PHOTO)

      val written = exported(probe.plan(composition(Clip(still)), ExportSpec()))

      eightBitFrameAt(written.file, PHOTO / 2).photoCoverage() shouldBeAbove COVERED
    }

  @Test
  fun aVideoPhotoVideoCompositionPutsThePhotoInTheMiddleOfItsOwnSpan() =
    runTest(timeout = TIMEOUT) {
      val first = probe.fixture(CLIP)
      val last = probe.fixture(CLIP_B)
      val edit = composition(Clip(first), Clip(stillSource(PHOTO)), Clip(last))

      val written = exported(probe.plan(edit, ExportSpec(heightPx = 240)))

      written.info.duration shouldBeCloseTo CLIP_LENGTH + PHOTO + CLIP_LENGTH
      val opening = eightBitFrameAt(written.file, CLIP_LENGTH + EDGE)
      val middle = eightBitFrameAt(written.file, CLIP_LENGTH + PHOTO * MIDDLE)
      val closing = eightBitFrameAt(written.file, CLIP_LENGTH + PHOTO - EDGE)
      val before = eightBitFrameAt(written.file, CLIP_LENGTH / 2)
      val after = eightBitFrameAt(written.file, CLIP_LENGTH + PHOTO + CLIP_LENGTH / 2)

      middle.gainedOver(before, WHOLE_FRAME) shouldBeAbove COVERED
      middle.gainedOver(after, WHOLE_FRAME) shouldBeAbove COVERED
      opening.gainedOver(before, WHOLE_FRAME) shouldBeAbove COVERED
      closing.gainedOver(after, WHOLE_FRAME) shouldBeAbove COVERED
    }

  @Test
  fun aStillHandedOverAsBytesIsExportedTheSameAsOneOnDisk() =
    runTest(timeout = TIMEOUT) {
      val still = MediaSource.Image(ImageSource.ofBytes(photoFile().readBytes()), PHOTO)

      val written = exported(probe.plan(composition(Clip(still)), ExportSpec()))

      written.info.duration shouldBeCloseTo PHOTO
      eightBitFrameAt(written.file, PHOTO / 2).photoCoverage() shouldBeAbove COVERED
    }

  @Test
  fun aTrimmedStillIsHeldForTheLengthTheTrimKept() =
    runTest(timeout = TIMEOUT) {
      val trimmed = Clip(stillSource(4.seconds), trim = TimeRange.of(1.seconds, 3.seconds))

      val written = exported(probe.plan(composition(trimmed), ExportSpec()))

      written.info.duration shouldBeCloseTo 2.seconds
      eightBitFrameAt(written.file, 1.seconds).photoCoverage() shouldBeAbove COVERED
    }

  @Test
  fun aCompositionCarryingAStillIsNeverCopied() =
    runTest(timeout = TIMEOUT) {
      val source = probe.fixture(CLIP)
      val alone = probe.plan(composition(Clip(source)), ExportSpec())
      withClue("the video clip on its own was expected to copy across") {
        (alone.path == ExportPath.Copy) shouldBe true
      }

      val withStill = probe.plan(composition(Clip(source), Clip(stillSource(PHOTO))), ExportSpec())

      withStill.path shouldBe ExportPath.Transcode
    }

  @Test
  fun theClipAfterAStillOpensOnItsOwnFirstSlot() =
    runTest(timeout = TIMEOUT) {
      val source = probe.fixture(CLIP)
      val held = outputSlotTime(STILL_SLOTS, FrameRate.of(FRAME_RATE))
      val edit = composition(Clip(stillSource(held)), Clip(source, trim = TimeRange.of(Duration.ZERO, 1.seconds)))

      val written = exported(probe.plan(edit, ExportSpec(frameRate = FrameRate.of(FRAME_RATE))))

      val times = videoSampleTimes(written.file)
      withClue("one sample for each slot: $times") {
        times.size.toLong() shouldBe outputSlotOf(held + 1.seconds, FrameRate.of(FRAME_RATE))
      }
      times.forEachIndexed { slot, time ->
        withClue("sample $slot is off its slot: $times") {
          time shouldBe
            outputSlotTime(slot.toLong(), FrameRate.of(FRAME_RATE))
        }
      }
    }

  @Test
  fun aStillHeldASecondAtAnNtscRateWritesASampleOnEverySlot() =
    runTest(timeout = TIMEOUT) {
      val rate = FrameRate.ntsc(FRAME_RATE)
      val edit =
        composition(
          Clip(stillSource(1.seconds)),
          Clip(probe.fixture(CLIP), trim = TimeRange.of(Duration.ZERO, 1.seconds)),
        )

      val written = exported(probe.plan(edit, ExportSpec(frameRate = rate)))

      assertOnTheSlots(videoSampleTimes(written.file), (0 until outputSlotOf(2.seconds, rate)).toList(), rate)
    }

  @Test
  fun aPhotoIsHeldForTheEditedItemsLengthAndNotTheImageFields() =
    runTest(timeout = TIMEOUT) {
      val mediaItem =
        MediaItem
          .Builder()
          .setUri(Uri.fromFile(photoFile()))
          .setMimeType("image/png")
          .setImageDurationMs(DISAGREEING.inWholeMilliseconds)
          .build()
      val item =
        EditedMediaItem
          .Builder(mediaItem)
          .setDurationUs(PHOTO.inWholeMicroseconds)
          .setFrameRate(FRAME_RATE)
          .build()
      val sequence = EditedMediaItemSequence.Builder(setOf(C.TRACK_TYPE_VIDEO)).addItem(item).build()

      val written = transformed(Media3Composition.Builder(sequence).build())

      val probed = probe.infoOf(MediaSource.ofPath(written.path))
      probed.duration shouldBeCloseTo PHOTO
    }

  private suspend fun transformed(composition: Media3Composition): File {
    val output = File(probe.context.cacheDir, "still-duration-contract.mp4").apply { delete() }
    val thread = HandlerThread("still-duration-contract").apply { start() }
    val finished = CompletableDeferred<Unit>()

    try {
      Handler(thread.looper).post {
        try {
          Transformer
            .Builder(probe.context)
            .setLooper(thread.looper)
            .addListener(
              object : Transformer.Listener {
                override fun onCompleted(
                  composition: Media3Composition,
                  result: ExportResult,
                ) {
                  finished.complete(Unit)
                }

                override fun onError(
                  composition: Media3Composition,
                  result: ExportResult,
                  exception: ExportException,
                ) {
                  finished.completeExceptionally(exception)
                }
              },
            ).build()
            .start(composition, output.path)
        } catch (rejected: RuntimeException) {
          finished.completeExceptionally(rejected)
        }
      }
      withContext(Dispatchers.Default) { finished.await() }
    } finally {
      thread.quitSafely()
    }

    return output
  }

  private suspend fun exported(plan: ExportPlan): Written {
    val file = probe.export(plan)
    val probed = probe.infoOf(MediaSource.ofPath(file.path))
    return Written(file, probed)
  }

  private fun composition(vararg clips: Clip) = Composition(listOf(Track(clips.toList())))

  private fun stillSource(duration: Duration) = MediaSource.Image(ImageSource.ofPath(photoFile().path), duration)

  private fun photoFile(): File {
    val file = File(probe.context.cacheDir, "image-export-photo.png")
    if (file.exists()) return file

    val bitmap = Bitmap.createBitmap(PHOTO_WIDTH, PHOTO_HEIGHT, Bitmap.Config.ARGB_8888)
    bitmap.eraseColor(BADGE_COLOR.argb)
    file.writeAtomically { bitmap.compress(Bitmap.CompressFormat.PNG, PNG_QUALITY, it) }
    return file
  }

  private fun Bitmap.photoCoverage(): Float = badgeFraction(WHOLE_FRAME)

  private infix fun Float.shouldBeAbove(floor: Float) =
    withClue("expected more than $floor of the frame to read as the photo, got $this") { (this > floor) shouldBe true }

  private infix fun Duration.shouldBeCloseTo(expected: Duration) =
    withClue("expected about $expected, got $this") {
      ((this - expected).absoluteValue <= DURATION_TOLERANCE) shouldBe true
    }

  private class Written(
    val file: File,
    val info: MediaInfo,
  )

  private companion object {
    val CLIP_LENGTH = 2.seconds
    val PHOTO = 2.seconds

    val DISAGREEING = 500.milliseconds
    const val FRAME_RATE = 30

    const val STILL_SLOTS = 31L

    val EDGE = 200.milliseconds

    const val MIDDLE = 0.4

    const val PHOTO_WIDTH = 640
    const val PHOTO_HEIGHT = 360

    val WHOLE_FRAME = Region(0f, 0f, 1f, 1f)

    val DURATION_TOLERANCE = 150.milliseconds
  }
}
