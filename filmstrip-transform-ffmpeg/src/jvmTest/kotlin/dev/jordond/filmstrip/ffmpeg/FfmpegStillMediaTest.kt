package dev.jordond.filmstrip.ffmpeg

import dev.jordond.filmstrip.color.ArgbColor
import dev.jordond.filmstrip.color.pictureSrgbCodes
import dev.jordond.filmstrip.edit.Clip
import dev.jordond.filmstrip.edit.ClipSpeed
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.edit.Track
import dev.jordond.filmstrip.edit.TrackContent
import dev.jordond.filmstrip.edit.outputSlotsOf
import dev.jordond.filmstrip.export.AdjustmentKind
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.export.Verdict
import dev.jordond.filmstrip.ffmpeg.support.Codes
import dev.jordond.filmstrip.ffmpeg.support.ExportConstants.TIMEOUT
import dev.jordond.filmstrip.ffmpeg.support.FfmpegExportFixture
import dev.jordond.filmstrip.ffmpeg.support.FilterFrames
import dev.jordond.filmstrip.ffmpeg.support.StillPictures
import dev.jordond.filmstrip.ffmpeg.support.assertCodesNear
import dev.jordond.filmstrip.ffmpeg.support.authoredCodes
import dev.jordond.filmstrip.ffmpeg.support.mixedCodes
import dev.jordond.filmstrip.ffmpeg.support.writtenFrames
import dev.jordond.filmstrip.geometry.MAX_STILL_FRAME
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.geometry.frameWithin
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.test.AnimatedApngs
import dev.jordond.filmstrip.test.AnimatedGifs
import dev.jordond.filmstrip.test.AnimatedPictures
import dev.jordond.filmstrip.test.AnimatedWebps
import dev.jordond.filmstrip.test.IccPictures
import io.kotest.assertions.withClue
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.time.Duration.Companion.seconds

class FfmpegStillMediaTest {
  private val fixture = FfmpegExportFixture()
  private val spec = ExportSpec().withFrameRate(FrameRate.of(RATE))

  @Test
  fun `a flat still exports at its size and holds its colour for every slot`() =
    runTest(timeout = TIMEOUT) {
      if (!fixture.available()) return@runTest
      val still = StillPictures.source(StillPictures.flat(ORANGE, SIZE), 2.seconds)
      val plan = fixture.plannedRun(Composition(listOf(Track(listOf(Clip(still))))), spec)

      val written = fixture.writtenFrames(plan)

      written.size shouldBe SIZE
      written.frames.size.toLong() shouldBe
        outputSlotsOf(TimeRange.of(0.seconds, plan.duration), FrameRate.of(RATE)).count().toLong()
      for (slot in listOf(0, written.frames.size / 2, written.frames.size - 1)) {
        assertCodesNear(written.codesAt(slot), authoredCodes(ORANGE), TOLERANCE, "slot $slot")
      }
    }

  @Test
  fun `an animated picture shows its first frame whatever its container`() =
    runTest(timeout = TIMEOUT) {
      if (!fixture.available()) return@runTest
      val canvas = AnimatedPictures.CANVAS
      val ops =
        listOf(
          AnimatedPictures.Op(0, 0, AnimatedPictures.Tiles.RED),
          AnimatedPictures.Op(0, 0, AnimatedPictures.Tiles.GREEN),
        )
      val first = AnimatedPictures.canvases(canvas, ops).first()
      val pictures =
        listOf(
          "gif" to AnimatedGifs.bytes(canvas, ops, loops = 0),
          "apng" to AnimatedApngs.bytes(canvas, ops),
          "webp" to AnimatedWebps.bytes(canvas, ops),
        )
      for ((name, bytes) in pictures) {
        val plan =
          withClue(name) {
            fixture.plannedRun(Composition(listOf(Track(listOf(Clip(StillPictures.source(bytes)))))), spec)
          }
        val written = fixture.writtenFrames(plan)
        val x = written.size.width / 4
        val y = written.size.height / 4
        val expected =
          first[
            (y * canvas.height / written.size.height) * canvas.width +
              x * canvas.width / written.size.width,
          ]

        withClue(name) {
          assertCodesNear(
            written.codesAt(
              MIDDLE_SLOT,
              dev.jordond.filmstrip.ffmpeg.support
                .Probe(x, y),
            ),
            authoredCodes(ArgbColor(expected)),
            SMALL_FRAME_TOLERANCE,
            name,
          )
        }
      }
    }

  @Test
  fun `a display p3 picture is drawn in the sRGB codes core converts it to`() =
    runTest(timeout = TIMEOUT) {
      if (!fixture.available()) return@runTest
      val picture = IccPictures.DISPLAY_P3
      val bytes = picture.pngOf(SIZE)
      val plan = fixture.plannedRun(Composition(listOf(Track(listOf(Clip(StillPictures.source(bytes)))))), spec)

      val written = fixture.writtenFrames(plan)

      val color =
        dev.jordond.filmstrip.picture
          .pictureColor(bytes)
      val expected = pictureSrgbCodes(color, intArrayOf(picture.texel)).single()
      assertCodesNear(written.codesAt(MIDDLE_SLOT), authoredCodes(ArgbColor(expected)), TOLERANCE, "display p3")
    }

  @Test
  fun `trim and speed on a still only change how long it is held`() =
    runTest(timeout = TIMEOUT) {
      if (!fixture.available()) return@runTest
      val still = StillPictures.source(StillPictures.flat(ORANGE, SIZE), 2.seconds)
      val trimmed = Clip(still, trim = TimeRange.of(0.5.seconds, 1.5.seconds))
      val faster = Clip(still, speed = ClipSpeed.Constant(2.0))

      val trimmedPlan = fixture.plannedRun(Composition(listOf(Track(listOf(trimmed)))), spec)
      val fasterPlan = fixture.plannedRun(Composition(listOf(Track(listOf(faster)))), spec)

      trimmedPlan.duration shouldBe 1.seconds
      fasterPlan.duration shouldBe 2.seconds
      val written = fixture.writtenFrames(trimmedPlan)
      assertCodesNear(written.codesAt(written.frames.size / 2), authoredCodes(ORANGE), TOLERANCE, "trimmed hold")
    }

  @Test
  fun `a half transparent still is laid over the black fill at half`() =
    runTest(timeout = TIMEOUT) {
      if (!fixture.available()) return@runTest
      val still = StillPictures.source(StillPictures.flat(ArgbColor(HALF_ORANGE), SIZE), 1.seconds)
      val plan = fixture.plannedRun(Composition(listOf(Track(listOf(Clip(still))))), spec)

      val written = fixture.writtenFrames(plan)

      val expected = mixedCodes(authoredCodes(ArgbColor(BLACK)), authoredCodes(ORANGE), 0.5)
      assertCodesNear(written.codesAt(MIDDLE_SLOT), expected, TOLERANCE + 2, "half alpha")
    }

  @Test
  fun `a still on an audio track opens no picture and leaves the primary audio alone`() =
    runTest(timeout = TIMEOUT) {
      if (!fixture.available()) return@runTest
      val still = StillPictures.source(StillPictures.flat(ORANGE, SIZE), 1.seconds)
      val primary = StillPictures.source(StillPictures.flat(ORANGE, SIZE), 1.seconds)
      val composition =
        Composition(listOf(Track(listOf(Clip(primary))), Track(listOf(Clip(still)), TrackContent.Audio)))

      val lowered = fixture.plannedLowering(composition, spec, listOf(primary))

      lowered.graph
        .shouldNotBeNull()
        .inputs.size shouldBe 1
    }

  @Test
  fun `a looping track of stills shows each colour again on every pass`() =
    runTest(timeout = TIMEOUT) {
      if (!fixture.available()) return@runTest
      val first = StillPictures.source(StillPictures.flat(ORANGE, SIZE), 0.5.seconds)
      val second = StillPictures.source(StillPictures.flat(BLUE, SIZE), 0.5.seconds)
      val bed = MediaSource.ofPath(fixture.bed.absolutePath)
      val composition =
        Composition(
          listOf(
            Track(listOf(Clip(first), Clip(second)), looping = true),
            Track(listOf(Clip(bed, trim = TimeRange.of(0.seconds, 2.seconds))), TrackContent.Audio),
          ),
        )
      val plan = fixture.plannedRun(composition, spec)

      val written = fixture.writtenFrames(plan)

      val perClip = RATE / 2
      val expected = listOf(ORANGE, BLUE, ORANGE, BLUE)
      expected.forEachIndexed { pass, color ->
        val slot = pass * perClip + perClip / 2
        assertCodesNear(written.codesAt(slot), authoredCodes(color), TOLERANCE, "slot $slot")
      }
    }

  @Test
  fun `a photo past the still frame limit is held to it`() =
    runTest(timeout = TIMEOUT) {
      if (!fixture.available()) return@runTest
      val large = Size(MAX_STILL_FRAME.width + 560, MAX_STILL_FRAME.height + 315)
      val still = StillPictures.source(StillPictures.flat(ORANGE, large), 1.seconds)
      val plan =
        fixture.plannedRun(
          Composition(listOf(Track(listOf(Clip(still))))),
          ExportSpec().withFrameRate(FrameRate.of(2)),
        )

      plan.output.size shouldBe frameWithin(large, MAX_STILL_FRAME)
      val written = fixture.writtenFrames(plan)
      assertCodesNear(written.codesAt(written.frames.size / 2), authoredCodes(ORANGE), TOLERANCE, "large still")
    }

  @Test
  fun `a preview frame of a still equals the export slot`() =
    runTest(timeout = TIMEOUT) {
      if (!fixture.available()) return@runTest
      val still = StillPictures.source(StillPictures.flat(ORANGE, SIZE), 2.seconds)
      val composition = Composition(listOf(Track(listOf(Clip(still)))))
      val plan = fixture.plannedRun(composition, spec)
      val slot = (1.5 * RATE).toInt()

      val exported = fixture.writtenFrames(plan).codesAt(slot)
      val previewed = FilterFrames().planesAt(composition, slot, spec)

      val probe = plan.output.size
      val luma = previewed.luma(probe.width / 2, probe.height / 2)
      val cb = previewed.cb(probe.width / 4, probe.height / 4)
      val cr = previewed.cr(probe.width / 4, probe.height / 4)
      assertCodesNear(Codes(luma, cb, cr), exported, TOLERANCE, "slot $slot")
    }

  @Test
  fun `a still beside an hdr clip is tone mapped and drawn in its own colour`() =
    runTest(timeout = TIMEOUT) {
      if (!fixture.available() || !fixture.hdr.isFile) return@runTest
      val hdr = MediaSource.ofPath(fixture.hdr.absolutePath)
      val still = StillPictures.source(StillPictures.flat(ORANGE, SIZE), 1.seconds)
      val composition = Composition(listOf(Track(listOf(Clip(hdr), Clip(still)))))

      val verdict = fixture.filmstrip.plan(composition, spec)

      val degraded = verdict.shouldBeInstanceOf<Verdict.Degraded>()
      degraded.adjustments.map { it.kind } shouldContain AdjustmentKind.HdrToneMapped
      val written = fixture.writtenFrames(degraded.plan)
      assertCodesNear(written.codesAt(written.frames.size - 2), authoredCodes(ORANGE), TOLERANCE, "still after hdr")
    }

  private companion object {
    const val RATE = 25
    const val MIDDLE_SLOT = 10
    const val TOLERANCE = 3
    const val SMALL_FRAME_TOLERANCE = 10
    val SIZE = Size(320, 192)
    val ORANGE = ArgbColor(0xFFE07020)
    val BLUE = ArgbColor(0xFF2040E0)
    const val HALF_ORANGE = 0x80E07020.toInt()
    const val BLACK = 0xFF000000.toInt()
  }
}
