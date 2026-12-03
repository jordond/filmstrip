package dev.jordond.filmstrip.player

import android.media.MediaExtractor
import android.media.MediaFormat
import dev.jordond.filmstrip.edit.CLIP_SPEED_RANGE
import dev.jordond.filmstrip.edit.Clip
import dev.jordond.filmstrip.edit.ClipSpeed
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.edit.Track
import dev.jordond.filmstrip.edit.outputLengthOf
import dev.jordond.filmstrip.edit.outputSlotOf
import dev.jordond.filmstrip.edit.outputSlotTime
import dev.jordond.filmstrip.edit.sourceLengthOf
import dev.jordond.filmstrip.effects.overlay.TextOverlay
import dev.jordond.filmstrip.effects.overlay.fade
import dev.jordond.filmstrip.geometry.Anchor
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.player.contract.asTestFrame
import dev.jordond.filmstrip.player.contract.awaitComposition
import dev.jordond.filmstrip.player.contract.awaitContract
import dev.jordond.filmstrip.player.contract.awaitFrame
import dev.jordond.filmstrip.player.contract.contractTest
import dev.jordond.filmstrip.player.contract.withEngine
import dev.jordond.filmstrip.player.internal.Media3PlayerEngine
import dev.jordond.filmstrip.player.internal.Media3PreviewPlanner
import dev.jordond.filmstrip.test.FrameCodes
import dev.jordond.filmstrip.test.TestFrame
import dev.jordond.filmstrip.test.compareFrames
import dev.jordond.filmstrip.test.eightBitFrameCodesCovering
import dev.jordond.filmstrip.transform.internal.nearestSourceFrame
import dev.jordond.filmstrip.transform.internal.sourceTimeOfSlot
import dev.jordond.filmstrip.transform.internal.steadySpeedSteps
import io.kotest.assertions.withClue
import io.kotest.matchers.doubles.shouldBeGreaterThan
import io.kotest.matchers.ints.shouldBeGreaterThanOrEqual
import io.kotest.matchers.ints.shouldBeLessThanOrEqual
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.CoroutineScope
import java.io.File
import kotlin.math.abs
import kotlin.test.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

class AndroidCaptionChromaMediaTest {
  @Test
  fun aFileKeepsEachChromaBlockWithinThePreviewAroundItOnAFadeAndAPlateauAtEverySpeed() =
    contractTest(timeout = BODY_TIMEOUT) { scope ->
      val moving = MediaSource.ofPath(movingFile().path)
      for ((speed, trim) in SPEEDS) {
        withClue("at $speed") { assertChromaBound(scope, moving, speed, trim) }
      }
    }

  @Test
  fun aFileKeepsItsOpeningFramesWithinTheOpeningBoundAtEverySpeed() =
    contractTest(timeout = BODY_TIMEOUT) { scope ->
      val moving = MediaSource.ofPath(movingFile().path)
      for ((speed, trim) in OPENING_SPEEDS) {
        withClue("at $speed over $trim") { assertOpeningFrames(scope, moving, speed, trim) }
      }
    }

  private suspend fun assertOpeningFrames(
    scope: CoroutineScope,
    moving: MediaSource,
    speed: Double,
    trim: TimeRange,
  ) {
    val edit = openingEdit(Clip(moving, trim, speed = ClipSpeed.Constant(speed)))
    val later = TimeRange.of(trim.start + FIXTURE_FRAME_STEP, checkNotNull(trim.endExclusive) + FIXTURE_FRAME_STEP)
    val file = androidExportedFile(edit)
    val matrix = limitedRangeMatrixOf(file)
    val slots = 0L until MEASURED_OPENING_FRAMES
    val engine =
      Media3PlayerEngine(scope, contractContext(), Media3PreviewPlanner(CONTRACT_COMPONENTS), PlayerConfig())

    withEngine(engine) { recorder ->
      engine.setQualityPolicy(PreviewQualityPolicy.Full)
      engine
        .awaitComposition(openingEdit(Clip(moving, later, speed = ClipSpeed.Constant(speed))))
        .shouldBeInstanceOf<SetCompositionResult.Success>()
      awaitContract("the edit a source frame later to be presentable") { recorder.lastState.hasComposition }
      val wrong =
        slots.map {
          engine.readback
            .awaitFrame(
              outputSlotTime(it, FrameRate.of(FIXTURE_FRAME_RATE)),
            ).asTestFrame()
        }

      engine.awaitComposition(edit).shouldBeInstanceOf<SetCompositionResult.Success>()
      awaitContract("the edit to be presentable") { recorder.lastState.hasComposition }

      slots.forEach { slot ->
        val position = outputSlotTime(slot, FrameRate.of(FIXTURE_FRAME_RATE))
        val shown = engine.readback.awaitFrame(position)
        val luma = androidExportFrameCovering(edit, position).bt709Luma()

        withClue("frame $slot at ${shown.presentationTime}") {
          lumaDb(luma, shown.asTestFrame()) shouldBeGreaterThan lumaDb(luma, wrong[slot.toInt()])
          assertChromaWithin(
            eightBitFrameCodesCovering(file, position),
            shown.asTestFrame(),
            matrix,
            OPENING_CHROMA_MARGIN,
          )
        }
      }
    }
  }

  private fun lumaDb(
    written: TestFrame,
    preview: TestFrame,
  ): Double = compareFrames(written, preview.bt709Luma()).psnrDb

  private fun openingEdit(clip: Clip): Composition =
    Composition(
      tracks = listOf(Track(listOf(clip))),
      effects =
        listOf(
          TextOverlay(
            text = "Speed",
            anchor = Anchor.Center,
            animation = fade(inDuration = outputSlotTime(MEASURED_OPENING_FRAMES, FrameRate.of(FIXTURE_FRAME_RATE))),
          ),
        ),
    )

  private suspend fun assertChromaBound(
    scope: CoroutineScope,
    moving: MediaSource,
    speed: Double,
    trim: TimeRange,
  ) {
    val length = outputLengthOf(checkNotNull(trim.duration), speed)
    val clip = Clip(moving, trim, speed = ClipSpeed.Constant(speed))
    val edit = captionedEdit(moving, clip, length)
    val file = androidExportedFile(edit)
    val matrix = limitedRangeMatrixOf(file)
    val reads =
      listOf(
        "plateau" to slotAt(LEAD + length / 2),
        "fade" to heldSlotFrom(LEAD + length / 4 + length / 16, speed, trim.start),
      )
    val engine =
      Media3PlayerEngine(scope, contractContext(), Media3PreviewPlanner(CONTRACT_COMPONENTS), PlayerConfig())

    withEngine(engine) { recorder ->
      engine.setQualityPolicy(PreviewQualityPolicy.Full)
      engine
        .awaitComposition(Composition(listOf(Track(listOf(leadOf(moving), clip)))))
        .shouldBeInstanceOf<SetCompositionResult.Success>()
      awaitContract("the bare clip to be presentable") { recorder.lastState.hasComposition }
      val bare = reads.map { (_, position) -> engine.readback.awaitFrame(position).asTestFrame() }

      engine.awaitComposition(edit).shouldBeInstanceOf<SetCompositionResult.Success>()
      awaitContract("the edit to be presentable") { recorder.lastState.hasComposition }

      reads.forEachIndexed { index, (name, position) ->
        val shown = engine.readback.awaitFrame(position)
        val written = eightBitFrameCodesCovering(file, position)

        withClue("the $name at ${shown.presentationTime}") {
          largestMove(bare[index], shown.asTestFrame()) shouldBeGreaterThanOrEqual MIN_CAPTION_MOVE
          assertChromaWithin(written, shown.asTestFrame(), matrix, chromaMargin)
        }
      }
    }
  }

  private fun slotAt(position: Duration): Duration =
    outputSlotTime(outputSlotOf(position, FrameRate.of(FIXTURE_FRAME_RATE)), FrameRate.of(FIXTURE_FRAME_RATE))

  private fun heldSlotFrom(
    position: Duration,
    speed: Double,
    trimStart: Duration,
  ): Duration {
    val samples = (0L..SOURCE_FRAMES).map { FIXTURE_FRAME_STEP * it.toInt() }

    fun frameOf(slot: Long) =
      nearestSourceFrame(
        samples,
        sourceTimeOfSlot(
          trimStart,
          LEAD,
          steadySpeedSteps(speed, Duration.INFINITE),
          slot,
          FrameRate.of(FIXTURE_FRAME_RATE),
          trimStart,
        ),
      )
    val from = outputSlotOf(position, FrameRate.of(FIXTURE_FRAME_RATE))
    val held = (from..from + HELD_SEARCH_SLOTS).firstOrNull { frameOf(it) == frameOf(it - 1) } ?: from
    return outputSlotTime(held, FrameRate.of(FIXTURE_FRAME_RATE))
  }

  private val chromaMargin: Int get() = if (onMeasuredEncoder) MEASURED_CHROMA_MARGIN else ANY_ENCODER_CHROMA_MARGIN

  private fun largestMove(
    bare: TestFrame,
    captioned: TestFrame,
  ): Int =
    bare.pixels.indices.maxOf { index ->
      abs((bare.pixels[index].toInt() and BYTE) - (captioned.pixels[index].toInt() and BYTE))
    }

  private fun assertChromaWithin(
    written: FrameCodes,
    shown: TestFrame,
    matrix: Int,
    margin: Int,
  ) {
    val cb = PlaneReading(written::cbAt) { x, y -> shown.cbCodeAt(x, y, matrix) }
    val cr = PlaneReading(written::crAt) { x, y -> shown.crCodeAt(x, y, matrix) }

    withClue("Cb") { cb.furthestPast(shown) shouldBeLessThanOrEqual margin }
    withClue("Cr") { cr.furthestPast(shown) shouldBeLessThanOrEqual margin }
  }

  private suspend fun movingFile(): File =
    androidExportedFile(
      Composition(
        listOf(Track(List(SOURCE_RUNS) { Clip(androidFixtureClip(), SOURCE, effects = listOf(FIXTURE_PAN)) })),
      ),
    )

  private fun leadOf(moving: MediaSource): Clip = Clip(moving, TimeRange.of(Duration.ZERO, LEAD))

  private fun captionedEdit(
    moving: MediaSource,
    clip: Clip,
    length: Duration,
  ): Composition =
    Composition(
      tracks = listOf(Track(listOf(leadOf(moving), clip), fadeIn = LEAD + length / 4)),
      effects =
        listOf(
          TextOverlay(
            text = "Speed",
            anchor = Anchor.Center,
            visibleDuring = TimeRange.of(LEAD + length / 4, LEAD + length * 3 / 4),
            animation = fade(inDuration = length / 8),
          ),
        ),
    )

  private fun limitedRangeMatrixOf(file: File): Int {
    val extractor = MediaExtractor().apply { setDataSource(file.path) }
    try {
      val format =
        (0 until extractor.trackCount)
          .map { extractor.getTrackFormat(it) }
          .first { it.getString(MediaFormat.KEY_MIME).orEmpty().startsWith("video/") }
      format.getInteger(MediaFormat.KEY_COLOR_RANGE) shouldBe MediaFormat.COLOR_RANGE_LIMITED
      return when (val standard = format.getInteger(MediaFormat.KEY_COLOR_STANDARD)) {
        MediaFormat.COLOR_STANDARD_BT709 -> BT709_MATRIX
        MediaFormat.COLOR_STANDARD_BT601_NTSC -> BT601_NTSC_MATRIX
        MediaFormat.COLOR_STANDARD_BT601_PAL -> BT601_PAL_MATRIX
        else -> error("$file records color standard $standard")
      }
    } finally {
      extractor.release()
    }
  }

  private companion object {
    const val MEASURED_CHROMA_MARGIN = 5

    const val ANY_ENCODER_CHROMA_MARGIN = 10

    const val OPENING_CHROMA_MARGIN = 16
    const val MIN_CAPTION_MOVE = 16
    const val SOURCE_RUNS = 8
    const val BYTE = 0xFF
    const val BT601_NTSC_MATRIX = 6
    const val BT601_PAL_MATRIX = 5

    val SOURCE = TimeRange.of(Duration.ZERO, 1_500.milliseconds)
    val BODY_TIMEOUT = 5.minutes

    val LEAD = 500.milliseconds

    val SPEEDS =
      listOf(
        CLIP_SPEED_RANGE.start to TimeRange.of(LEAD, LEAD + 160.milliseconds),
        0.25 to TimeRange.of(LEAD, LEAD + 900.milliseconds),
        0.5 to TimeRange.of(LEAD, LEAD + 900.milliseconds),
        0.7 to TimeRange.of(LEAD, LEAD + 900.milliseconds),
        1.5 to TimeRange.of(LEAD, LEAD + 900.milliseconds),
        CLIP_SPEED_RANGE.endInclusive to
          TimeRange.of(LEAD + 1.seconds / 120, LEAD + 1.seconds / 120 + 10_240.milliseconds),
      )

    const val SOURCE_FRAMES = 450L
    const val HELD_SEARCH_SLOTS = 8L

    val SHORT_SLOW_LENGTH =
      outputSlotTime(MEASURED_OPENING_FRAMES + 1, FrameRate.of(FIXTURE_FRAME_RATE)) - FIXTURE_FRAME_STEP / 4

    val OPENING_SPEEDS =
      listOf(
        CLIP_SPEED_RANGE.start to
          TimeRange.of(
            Duration.ZERO,
            sourceLengthOf(SHORT_SLOW_LENGTH, CLIP_SPEED_RANGE.start),
          ),
        CLIP_SPEED_RANGE.start to TimeRange.of(Duration.ZERO, 210.milliseconds),
        1.5 to TimeRange.of(Duration.ZERO, 900.milliseconds),
        CLIP_SPEED_RANGE.endInclusive to TimeRange.of(1.seconds / 120, 1.seconds / 120 + 10_240.milliseconds),
      )
  }
}

internal class PlaneReading(
  val stored: (Int, Int) -> Int,
  val preview: (Int, Int) -> Int,
) {
  fun furthestPast(shown: TestFrame): Int {
    var furthest = Int.MIN_VALUE
    for (row in 0 until shown.size.height / 2) {
      for (column in 0 until shown.size.width / 2) {
        val around = aroundBlock(shown, column, row)
        val code = stored(column, row)
        furthest = maxOf(furthest, around.first - code, code - around.last)
      }
    }
    return furthest
  }

  private fun aroundBlock(
    shown: TestFrame,
    column: Int,
    row: Int,
  ): IntRange {
    var low = Int.MAX_VALUE
    var high = Int.MIN_VALUE
    for (y in row * 2 - 1..row * 2 + 2) {
      for (x in column * 2 - 1..column * 2 + 2) {
        val code = preview(x.coerceIn(0, shown.size.width - 1), y.coerceIn(0, shown.size.height - 1))
        low = minOf(low, code)
        high = maxOf(high, code)
      }
    }
    return low..high
  }
}
