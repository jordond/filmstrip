package dev.jordond.filmstrip.player.internal

import dev.jordond.filmstrip.Cancellable
import dev.jordond.filmstrip.color.ArgbColor
import dev.jordond.filmstrip.edit.Clip
import dev.jordond.filmstrip.edit.ClipSpeed
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.Track
import dev.jordond.filmstrip.edit.outputSlotOf
import dev.jordond.filmstrip.edit.outputSlotTime
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.geometry.Fill
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media.FrameResult
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.player.CONTRACT_COMPONENTS
import dev.jordond.filmstrip.player.PreviewQualityPolicy
import dev.jordond.filmstrip.player.ReadbackFrame
import dev.jordond.filmstrip.player.ReadbackResult
import dev.jordond.filmstrip.player.contract.awaitContract
import dev.jordond.filmstrip.player.contract.contractTest
import dev.jordond.filmstrip.player.contractContext
import dev.jordond.filmstrip.player.contractRoutes
import dev.jordond.filmstrip.player.internal.thumbnail.Media3ThumbnailPlanner
import dev.jordond.filmstrip.player.internal.thumbnail.Media3ThumbnailSource
import dev.jordond.filmstrip.player.toMedia3PreviewOnDeviceRoute
import dev.jordond.filmstrip.test.HevcAlphaClips
import dev.jordond.filmstrip.test.TestFrame
import dev.jordond.filmstrip.test.WebmAlphaClips
import dev.jordond.filmstrip.test.writeAtomically
import dev.jordond.filmstrip.thumbnail.ThumbnailRequest
import dev.jordond.filmstrip.thumbnail.ThumbnailSource
import dev.jordond.filmstrip.transform.internal.geometry.blendOverFill
import dev.jordond.filmstrip.transform.internal.nearestSourceFrame
import io.kotest.assertions.withClue
import io.kotest.matchers.doubles.shouldBeLessThanOrEqual
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.suspendCancellableCoroutine
import java.io.File
import kotlin.coroutines.resume
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.fail
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

@OptIn(ExperimentalEncodingApi::class)
class AndroidSourceAlphaPreviewMediaTest {
  @Test
  fun aVp9WebmOverASolidFillReadsBackItsRampAlpha() = contractTest { scope -> assertReadsBack(scope, ramp()) }

  @Test
  fun aLayeredHevcClipOverASolidFillReadsBackItsRampAlpha() =
    contractTest { scope -> assertReadsBack(scope, hevcRamp()) }

  private suspend fun assertReadsBack(
    scope: CoroutineScope,
    source: MediaSource,
  ) {
    for ((position, frame) in listOf(300.milliseconds to 3, 1400.milliseconds to 14, 600.milliseconds to 6)) {
      val black = readAt(scope, source, BLACK, position)
      val white = readAt(scope, source, WHITE, position)
      for ((row, alpha) in listOf(
        TOP_ROW to WebmAlphaClips.alphaAt(frame),
        BOTTOM_ROW to WebmAlphaClips.bottomAlphaAt(frame),
      )) {
        val read = (0..2).map { white.channelAt(row, it) - black.channelAt(row, it) }.average()
        val expected = blendOverFill(0, alpha, WHITE_CODE) - blendOverFill(0, alpha, 0)
        withClue("at $position, row $row, read $read, expected $expected") {
          abs(read - expected) shouldBeLessThanOrEqual RAMP_ALPHA_CODES
        }
      }
    }
  }

  @Test
  fun aVp9WebmOnAHeldSlotPastHalfwayReadsBackTheFrameItHoldsNotTheNext() =
    contractTest { scope -> assertHeldSlot(scope, ramp()) }

  @Test
  fun aLayeredHevcClipOnAHeldSlotPastHalfwayReadsBackTheFrameItHoldsNotTheNext() =
    contractTest { scope -> assertHeldSlot(scope, hevcRamp()) }

  private suspend fun assertHeldSlot(
    scope: CoroutineScope,
    source: MediaSource,
  ) {
    val slowed = Clip(source, speed = ClipSpeed.Constant(HELD_SPEED))
    val times = List(WebmAlphaClips.RAMP_FRAMES) { FRAME_STEP * it }
    for (position in listOf(760.milliseconds, 1160.milliseconds)) {
      val slotTime = outputSlotTime(outputSlotOf(position, THIRTY), THIRTY)
      val frame = checkNotNull(nearestSourceFrame(times, slotTime * HELD_SPEED))
      val black = readAt(scope, slowed, BLACK, position, THIRTY)
      val white = readAt(scope, slowed, WHITE, position, THIRTY)
      for ((row, alpha) in listOf(
        TOP_ROW to WebmAlphaClips.alphaAt(frame),
        BOTTOM_ROW to WebmAlphaClips.bottomAlphaAt(frame),
      )) {
        val read = (0..2).map { white.channelAt(row, it) - black.channelAt(row, it) }.average()
        val expected = blendOverFill(0, alpha, WHITE_CODE) - blendOverFill(0, alpha, 0)
        withClue("at $position, row $row, read $read, expected $expected") {
          abs(read - expected) shouldBeLessThanOrEqual RAMP_ALPHA_CODES
        }
      }
    }
  }

  @Test
  fun aVp9WebmThumbnailReadsItsRampAlpha() = contractTest { scope -> assertThumbnail(scope, ramp()) }

  @Test
  fun aLayeredHevcClipThumbnailReadsItsRampAlpha() = contractTest { scope -> assertThumbnail(scope, hevcRamp()) }

  private suspend fun assertThumbnail(
    scope: CoroutineScope,
    source: MediaSource,
  ) {
    val thumbnails: ThumbnailSource =
      Media3ThumbnailSource(
        scope = scope,
        context = contractContext(),
        planner = Media3ThumbnailPlanner(CONTRACT_COMPONENTS, routes = contractRoutes()),
      )
    val clip = Clip(source)
    for ((position, frame) in listOf(400.milliseconds to 4, 1800.milliseconds to 18)) {
      val black = thumbnails.awaitThumbnail(thumbnailOf(clip, BLACK, position))
      val white = thumbnails.awaitThumbnail(thumbnailOf(clip, WHITE, position))
      for ((row, alpha) in listOf(
        TOP_ROW to WebmAlphaClips.alphaAt(frame),
        BOTTOM_ROW to WebmAlphaClips.bottomAlphaAt(frame),
      )) {
        val read = (0..2).map { white.channelAt(row, it) - black.channelAt(row, it) }.average()
        val expected = blendOverFill(0, alpha, WHITE_CODE) - blendOverFill(0, alpha, 0)
        withClue("thumbnail at $position, row $row, read $read, expected $expected") {
          abs(read - expected) shouldBeLessThanOrEqual RAMP_ALPHA_CODES
        }
      }
    }
  }

  private fun thumbnailOf(
    clip: Clip,
    fill: ArgbColor,
    position: Duration,
  ) = ThumbnailRequest(
    Composition(listOf(Track(listOf(clip))), fill = Fill.Solid(fill)),
    position,
    THUMBNAIL_HEIGHT,
    REVISION,
    precise = true,
  )

  private suspend fun ThumbnailSource.awaitThumbnail(request: ThumbnailRequest): TestFrame =
    suspendCancellableCoroutine { continuation ->
      val handle: Cancellable =
        requestThumbnail(request) { result ->
          if (!continuation.isActive) return@requestThumbnail
          when (result) {
            is FrameResult.Success -> {
              continuation.resume(
                TestFrame(result.image.toRgba8888(), Size(result.image.widthPx, result.image.heightPx)),
              )
            }
            is FrameResult.Failure -> {
              continuation.resume(fail("the thumbnail failed: ${result.error.message}"))
            }
          }
        }
      continuation.invokeOnCancellation { handle.cancel() }
    }

  private fun TestFrame.channelAt(
    row: Double,
    channel: Int,
  ): Int = pixels[((size.height * row).toInt() * size.width + size.width / 2) * CHANNELS + channel].toInt() and BYTE

  private fun ramp(): MediaSource = written("preview-ramp-vp9.webm", WebmAlphaClips.RAMP_VP9)

  private fun hevcRamp(): MediaSource = written("preview-ramp-hevc.mov", HevcAlphaClips.RAMP)

  private fun written(
    name: String,
    encoded: String,
  ): MediaSource {
    val file = File(contractContext().cacheDir, name)
    file.writeAtomically { it.write(Base64.decode(encoded)) }
    return MediaSource.ofPath(file.path)
  }

  private suspend fun readAt(
    scope: CoroutineScope,
    source: Any,
    fill: ArgbColor,
    position: Duration,
    rate: FrameRate? = null,
  ): ReadbackFrame {
    val planner = Media3PreviewPlanner(CONTRACT_COMPONENTS, routes = contractRoutes())
    val clip = source as? Clip ?: Clip(source as MediaSource)
    val composition = Composition(listOf(Track(listOf(clip))), fill = Fill.Solid(fill))
    val spec = if (rate == null) ExportSpec() else ExportSpec(frameRate = rate)
    val plan =
      when (val result = planner.plan(composition, PreviewQualityPolicy.Full, spec)) {
        is PlanResult.Ready -> result.plan
        is PlanResult.Refused -> fail("the preview refused the ramp: ${result.error.message}")
      }
    val preview = plan.resolved.toMedia3PreviewOnDeviceRoute(plan.bounds)
    val readback = Media3FrameReadback(scope, contractContext(), { preview }, { SCALE }, { REVISION }, { null })
    try {
      var answer: ReadbackResult? = null
      readback.requestFrame(position) { answer = it }
      awaitContract("a readback at $position") { answer != null }
      return answer.shouldBeInstanceOf<ReadbackResult.Success>().frame
    } finally {
      readback.dispose()
    }
  }

  private fun ReadbackFrame.channelAt(
    row: Double,
    channel: Int,
  ): Int = pixels[((size.height * row).toInt() * size.width + size.width / 2) * CHANNELS + channel].toInt() and BYTE

  private companion object {
    const val SCALE = 1f
    const val REVISION = 1L
    const val CHANNELS = 4
    const val BYTE = 0xFF
    val BLACK = ArgbColor(0xFF000000)
    val WHITE = ArgbColor(0xFFFFFFFF)
    const val WHITE_CODE = 255
    const val TOP_ROW = 0.25
    const val BOTTOM_ROW = 0.75
    const val RAMP_ALPHA_CODES = 4.0
    const val HELD_SPEED = 0.5
    val FRAME_STEP = 100.milliseconds
    const val THUMBNAIL_HEIGHT = 96
    val THIRTY = FrameRate.of(30)
  }
}
