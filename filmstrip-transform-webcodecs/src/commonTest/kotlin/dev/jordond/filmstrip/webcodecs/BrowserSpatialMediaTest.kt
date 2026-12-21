package dev.jordond.filmstrip.webcodecs

import dev.jordond.filmstrip.ComponentRegistry
import dev.jordond.filmstrip.codec.AudioCodec
import dev.jordond.filmstrip.codec.VideoCodec
import dev.jordond.filmstrip.color.ArgbColor
import dev.jordond.filmstrip.color.BlurPlan
import dev.jordond.filmstrip.color.blurPlane
import dev.jordond.filmstrip.color.hlgNitsFromScene
import dev.jordond.filmstrip.color.hlgSceneFromDisplayNits
import dev.jordond.filmstrip.color.hlgSceneFromNits
import dev.jordond.filmstrip.color.nitsFromSdrSignal
import dev.jordond.filmstrip.color.sdrSignalFromHlgScene
import dev.jordond.filmstrip.color.sdrSignalFromNits
import dev.jordond.filmstrip.color.vignetteGain
import dev.jordond.filmstrip.edit.AudioSpec
import dev.jordond.filmstrip.edit.Clip
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.Track
import dev.jordond.filmstrip.edit.outputSlotTime
import dev.jordond.filmstrip.effect.EffectSpec
import dev.jordond.filmstrip.effects.BuiltInEffectResolver
import dev.jordond.filmstrip.effects.geometry.Crop
import dev.jordond.filmstrip.effects.overlay.ImageOverlay
import dev.jordond.filmstrip.effects.spatial.GaussianBlur
import dev.jordond.filmstrip.effects.spatial.Vignette
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.export.HdrMode
import dev.jordond.filmstrip.export.VideoRate
import dev.jordond.filmstrip.geometry.AspectRatio
import dev.jordond.filmstrip.geometry.Corner
import dev.jordond.filmstrip.geometry.Fill
import dev.jordond.filmstrip.geometry.Fit
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media.HdrTransfer
import dev.jordond.filmstrip.media.ImageSource
import dev.jordond.filmstrip.media.MediaSink
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.test.OverlayPixels
import dev.jordond.filmstrip.test.encodesHdr
import dev.jordond.filmstrip.transform.internal.ResolveResult
import dev.jordond.filmstrip.webcodecs.internal.BrowserProber
import dev.jordond.filmstrip.webcodecs.internal.preview.PreviewFrame
import dev.jordond.filmstrip.webcodecs.internal.preview.toBrowserPreview
import io.kotest.assertions.withClue
import io.kotest.matchers.comparables.shouldBeGreaterThan
import io.kotest.matchers.comparables.shouldBeLessThanOrEqualTo
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.test.runTest
import kotlin.math.abs
import kotlin.test.Test

class BrowserSpatialMediaTest {
  @Test
  fun aBlurAtExportHeightMatchesTheSharedPlan() =
    runTest {
      assertBlurMatches(verticalEdge(), MID_SIGMA, heightPx = null, expectedWidth = WIDTH)
    }

  @Test
  fun aBlurAtPreviewHeightMatchesTheSharedPlan() =
    runTest {
      assertBlurMatches(verticalEdge(), MID_SIGMA, heightPx = HEIGHT / 2, expectedWidth = WIDTH / 2)
    }

  @Test
  fun aBlurOnAWidthItsFactorDoesNotDivideMatchesTheSharedPlan() =
    runTest {
      WIDTH % BlurPlan.of(UNEVEN_SIGMA.toDouble(), WIDTH).factor shouldBeGreaterThan 0

      assertBlurMatches(verticalEdge(), UNEVEN_SIGMA, heightPx = null, expectedWidth = WIDTH)
    }

  @Test
  fun aBlurAcrossAHorizontalEdgeMatchesTheSharedPlan() =
    runTest {
      val source =
        MediaSource.ofBytes(
          makePixelClip(WIDTH, HEIGHT, FRAMES, FrameRate.of(FRAME_RATE)) { _, _, y ->
            if (y <
              HEIGHT / 2
            ) {
              LIGHT
            } else {
              DARK
            }
          },
        )

      assertBlurMatches(source, MID_SIGMA, heightPx = null, expectedWidth = WIDTH)
    }

  @Test
  fun aCompositionBlurOnAContainedClipKeepsTheFillInTheBarsAndThePictureAtItsEdge() =
    runTest {
      val fill = Fill.Solid(FILL_ARGB)
      val layout = listOf<EffectSpec>(Crop(AspectRatio.Square, Fit.Contain))
      val plain = frameOf(listOf(Clip(verticalEdge())), effects = layout, fill = fill)
      val blurred = frameOf(listOf(Clip(verticalEdge())), effects = layout + GaussianBlur(MID_SIGMA), fill = fill)
      val width = plain.size.width
      val height = plain.size.height
      val pictureHeight = width.toDouble() * HEIGHT / WIDTH
      val top = (height - pictureHeight) / 2.0
      val alpha = DoubleArray(width * height) { if (it / width + 0.5 in top..(top + pictureHeight)) 1.0 else 0.0 }
      val firstRow = (0 until height).first { alpha[it * width] == 1.0 }
      firstRow shouldBeGreaterThan 0
      val middle = height / 2 * width
      val picture = DoubleArray(width * height) { plain.redAt(middle + it % width) / MAX_CODE }

      val reference = blurPlane(picture, alpha, width, height, MID_SIGMA.toDouble())
      val fillRed = FILL_ARGB.red.toDouble()
      var worst = 0.0
      for (index in reference.indices) {
        val expected = if (alpha[index] == 1.0) reference[index] * MAX_CODE else fillRed
        worst = maxOf(worst, abs(blurred.redAt(index) - expected))
      }
      val besideBar = (firstRow - 1) * width + width / 2
      withClue("the bar row beside the picture read ${blurred.redAt(besideBar)}") {
        blurred.redAt(besideBar) shouldBe fillRed
      }
      withClue(
        "the picture's first row read ${blurred.redAt(firstRow * width)} and its middle ${blurred.redAt(middle)}",
      ) {
        abs(blurred.redAt(firstRow * width) - blurred.redAt(middle)) shouldBeLessThanOrEqualTo DRAWN_CODES
      }
      withClue("the drawn blur is $worst codes off the shared reference over the fill at its worst pixel") {
        worst shouldBeLessThanOrEqualTo DRAWN_CODES
      }
    }

  @Test
  fun aBlurOnAKeptPqGradeMatchesTheSharedPlanOnTheSdrSignal() = runTest { assertKeptBlur(HdrTransfer.Pq) }

  @Test
  fun aBlurOnAKeptHlgGradeMatchesTheSharedPlanOnTheSdrSignal() = runTest { assertKeptBlur(HdrTransfer.Hlg) }

  @Test
  fun aVignetteAtPreviewHeightFollowsTheSharedGain() =
    runTest {
      val source = MediaSource.ofBytes(makeClip(WIDTH, HEIGHT, FRAMES, FrameRate.of(FRAME_RATE)) { _, _ -> Rgb.Grey })

      assertVignette(source, VIGNETTE_POINTS, onClip = true, contained = false, heightPx = HEIGHT / 2)
    }

  @Test
  fun aVignetteFollowsTheSharedGainAlongItsRamp() =
    runTest {
      val source = MediaSource.ofBytes(makeClip(WIDTH, HEIGHT, FRAMES, FrameRate.of(FRAME_RATE)) { _, _ -> Rgb.Grey })

      assertVignette(source, VIGNETTE_POINTS, onClip = true, contained = false)
    }

  @Test
  fun aClipVignetteOnAContainedClipSpansTheClipsOwnFrame() =
    runTest {
      val source = MediaSource.ofBytes(makeClip(WIDTH, HEIGHT, FRAMES, FrameRate.of(FRAME_RATE)) { _, _ -> Rgb.Grey })

      assertVignette(source, CONTAINED_POINTS, onClip = true, contained = true)
    }

  @Test
  fun aCompositionVignetteOnAContainedClipSpansTheLayout() =
    runTest {
      val source = MediaSource.ofBytes(makeClip(WIDTH, HEIGHT, FRAMES, FrameRate.of(FRAME_RATE)) { _, _ -> Rgb.Grey })

      assertVignette(source, CONTAINED_POINTS, onClip = false, contained = true)
    }

  @Test
  fun aVignetteOnAKeptPqGradeTakesTheSharedGainOnTheSdrSignal() = runTest { assertKeptGrade(HdrTransfer.Pq) }

  @Test
  fun aVignetteOnAKeptHlgGradeTakesTheSharedGainOnTheSdrSignal() = runTest { assertKeptGrade(HdrTransfer.Hlg) }

  @Test
  fun aClipOverlayStaysSharpOverTheBlur() =
    runTest {
      val source = MediaSource.ofBytes(makeClip(WIDTH, HEIGHT, FRAMES, FrameRate.of(FRAME_RATE)) { _, _ -> Rgb.Black })
      val overlay =
        ImageOverlay(ImageSource.ofBytes(OverlayPixels.pngOf(Size(4, 4), OVERLAY_ARGB)), Corner.TopStart, 0f, 0.25f)
      val sharp = frameOf(listOf(Clip(source, effects = listOf(overlay))))
      val blurred = frameOf(listOf(Clip(source, effects = listOf(GaussianBlur(0.1f), overlay))))

      val x = (WIDTH * 0.25 - 5.0) / WIDTH
      val y = 0.1
      withClue("the overlay read ${blurred.at(x, y)} over the blur and ${sharp.at(x, y)} without it") {
        blurred.at(x, y).isNear(sharp.at(x, y), DRAWN_CODES.toInt()) shouldBe true
      }
    }

  private suspend fun assertVignette(
    source: MediaSource,
    points: List<Pair<Double, Double>>,
    onClip: Boolean,
    contained: Boolean,
    heightPx: Int? = null,
  ) {
    val vignette = Vignette()
    val layout = if (contained) listOf<EffectSpec>(Crop(AspectRatio.Square, Fit.Contain)) else emptyList()
    val plain = frameOf(listOf(Clip(source)), heightPx, effects = layout)
    val drawn =
      if (onClip) {
        frameOf(listOf(Clip(source, effects = listOf(vignette))), heightPx, effects = layout)
      } else {
        frameOf(listOf(Clip(source)), heightPx, effects = layout + vignette)
      }
    heightPx?.let { drawn.size.height shouldBe it }
    val width = drawn.size.width.toDouble()
    val height = drawn.size.height.toDouble()
    val band = if (onClip) width * HEIGHT / WIDTH / height else 1.0
    val top = (1.0 - band) / 2.0

    for ((x, y) in points) {
      val gain =
        vignetteGain(
          ((x * width).toInt() + 0.5) / width,
          (((y * height).toInt() + 0.5) / height - top) / band,
          width / (height * band),
          vignette.intensity.toDouble(),
          vignette.radius.toDouble(),
          vignette.softness.toDouble(),
        )
      val expected = plain.at(x, y).red * gain
      val read = drawn.at(x, y).red
      withClue("at $x, $y the vignette read $read, and the shared gain $gain puts it at $expected") {
        abs(read - expected) shouldBeLessThanOrEqualTo DRAWN_CODES
      }
    }
  }

  private suspend fun assertKeptGrade(transfer: HdrTransfer) {
    if (!webCodecsFilmstrip().encodesHdr()) return

    val vignette = Vignette()
    val bytes = makeHdrClip(transfer, width = HDR_SIDE, height = HDR_SIDE) { KEPT_NITS }
    val composition =
      Composition(
        tracks = listOf(Track(listOf(Clip(MediaSource.ofBytes(bytes), effects = listOf(vignette))))),
        audio = AudioSpec.Remove,
      )
    val spec =
      ExportSpec(videoRate = VideoRate.Fixed(MEASURING_BITRATE), audioCodec = AudioCodec.None, hdr = HdrMode.KeepHdr)
    val success = exportOf(composition, MediaSink.Uri(""), spec)
    val frame = decodeTenBitFrames(outputOf(success), transfer).firstOrNull().shouldNotBeNull()

    val (x, y) = KEPT_POINT
    val gain =
      vignetteGain(
        ((x * frame.width).toInt() + 0.5) / frame.width,
        ((y * frame.height).toInt() + 0.5) / frame.height,
        frame.width.toDouble() / frame.height,
        vignette.intensity.toDouble(),
        vignette.radius.toDouble(),
        vignette.softness.toDouble(),
      ).toFloat()
    val read = frame.nitsAt(x, y)
    repeat(3) { channel ->
      val expected = nitsFromSdrSignal(sdrSignalFromNits(KEPT_NITS[channel]) * gain)
      withClue(
        "$transfer channel $channel read ${read[channel]}, and the gain $gain on the signal puts it at $expected",
      ) {
        abs(read[channel] - expected) shouldBeLessThanOrEqualTo maxOf(expected * KEPT_TOLERANCE, NITS_FLOOR)
      }
    }
  }

  private suspend fun assertBlurMatches(
    source: MediaSource,
    sigma: Float,
    heightPx: Int?,
    expectedWidth: Int,
  ) {
    val plain = frameOf(listOf(Clip(source)), heightPx)
    val blurred = frameOf(listOf(Clip(source, effects = listOf(GaussianBlur(sigma)))), heightPx)
    blurred.size.width shouldBe expectedWidth

    val width = plain.size.width
    val height = plain.size.height
    val plane = plain.redPlane()
    val reference = blurPlane(plane, DoubleArray(plane.size) { 1.0 }, width, height, sigma.toDouble())
    var worst = 0.0
    var spread = 0.0
    for (index in reference.indices) {
      worst = maxOf(worst, abs(blurred.redAt(index) - reference[index] * MAX_CODE))
      spread = maxOf(spread, abs(reference[index] - plane[index]) * MAX_CODE)
    }

    withClue("the reference blur moves the edge by $spread codes, so the read is not of a sharp frame") {
      spread shouldBeGreaterThan SHARP_SPREAD
    }
    withClue("the drawn blur is $worst codes off the shared reference at its worst pixel") {
      worst shouldBeLessThanOrEqualTo DRAWN_CODES
    }
  }

  private suspend fun assertKeptBlur(transfer: HdrTransfer) {
    if (!webCodecsFilmstrip().encodesHdr()) return

    val source =
      MediaSource.ofBytes(
        makeHdrClip(transfer, width = HDR_SIDE, height = HDR_SIDE) { y ->
          if (y <
            HDR_SIDE / 2
          ) {
            KEPT_TOP
          } else {
            KEPT_BOTTOM
          }
        },
      )
    val spec = ExportSpec(audioCodec = AudioCodec.None, frameRate = FrameRate.of(FRAME_RATE), hdr = HdrMode.KeepHdr)
    val plain = frameOf(listOf(Clip(source)), spec = spec)
    val drawn = frameOf(listOf(Clip(source, effects = listOf(GaussianBlur(MID_SIGMA)))), spec = spec)

    val pixels = HDR_SIDE * HDR_SIDE
    val signals =
      Array(pixels) {
        signalOf(
          DoubleArray(3) { channel ->
            nitsFromSdrSignal(plain.codeAt(it, channel) / MAX_CODE)
          },
          transfer,
        )
      }
    val opaque = DoubleArray(pixels) { 1.0 }
    val blurred =
      Array(3) { channel ->
        blurPlane(
          DoubleArray(pixels) {
            signals[it][channel]
          },
          opaque,
          HDR_SIDE,
          HDR_SIDE,
          MID_SIGMA.toDouble(),
        )
      }
    var worst = 0.0
    var spread = 0.0
    for (index in 0 until pixels) {
      val nits = nitsOf(DoubleArray(3) { blurred[it][index] }, transfer)
      repeat(3) { channel ->
        val expected = sdrSignalFromNits(nits[channel]).coerceAtMost(1.0) * MAX_CODE
        worst = maxOf(worst, abs(drawn.codeAt(index, channel) - expected))
        spread = maxOf(spread, abs(plain.codeAt(index, channel) - expected))
      }
    }
    withClue("the reference blur moves the edge by $spread codes, so the read is not of a sharp frame") {
      spread shouldBeGreaterThan SHARP_SPREAD
    }
    withClue("$transfer read $worst codes off the shared reference on the signal at its worst pixel") {
      worst shouldBeLessThanOrEqualTo DRAWN_CODES
    }
  }

  private fun signalOf(
    nits: DoubleArray,
    transfer: HdrTransfer,
  ): DoubleArray =
    when (transfer) {
      HdrTransfer.Pq -> DoubleArray(3) { sdrSignalFromNits(nits[it]) }
      HdrTransfer.Hlg -> hlgSceneFromNits(nits).let { scene -> DoubleArray(3) { sdrSignalFromHlgScene(scene[it]) } }
    }

  private fun nitsOf(
    signal: DoubleArray,
    transfer: HdrTransfer,
  ): DoubleArray =
    when (transfer) {
      HdrTransfer.Pq -> DoubleArray(3) { nitsFromSdrSignal(signal[it]) }
      HdrTransfer.Hlg -> hlgNitsFromScene(DoubleArray(3) { hlgSceneFromDisplayNits(nitsFromSdrSignal(signal[it])) })
    }

  private suspend fun verticalEdge(): MediaSource =
    MediaSource.ofBytes(
      makePixelClip(WIDTH, HEIGHT, FRAMES, FrameRate.of(FRAME_RATE)) { _, x, _ -> if (x < WIDTH / 2) LIGHT else DARK },
    )

  private fun PreviewFrame.redAt(index: Int): Double = codeAt(index, 0)

  private fun PreviewFrame.codeAt(
    index: Int,
    channel: Int,
  ): Double = (pixels[index * RGBA + channel].toInt() and BYTE_MASK).toDouble()

  private fun PreviewFrame.redPlane(): DoubleArray = DoubleArray(size.width * size.height) { redAt(it) / MAX_CODE }

  private suspend fun frameOf(
    clips: List<Clip>,
    heightPx: Int? = null,
    effects: List<EffectSpec> = emptyList(),
    fill: Fill = Fill.Black,
    spec: ExportSpec = ExportSpec(heightPx = heightPx, videoCodec = VideoCodec.H264),
  ): PreviewFrame {
    val composition =
      Composition(tracks = listOf(Track(clips)), effects = effects, audio = AudioSpec.Remove, fill = fill)
    val resolved =
      webCodecsExportEngine(
        components = ComponentRegistry.Builder().addEffectResolver(BuiltInEffectResolver()).build(),
        prober = BrowserProber(),
      ).resolve(composition, spec)
        .shouldBeInstanceOf<ResolveResult.Resolved>()
        .composition
    val preview = resolved.toBrowserPreview(composition)
    try {
      return preview.frameAt(outputSlotTime(MIDDLE_SLOT, FrameRate.of(FRAME_RATE))).shouldNotBeNull()
    } finally {
      preview.release()
    }
  }

  private companion object {
    const val WIDTH = 320
    const val HEIGHT = 180
    const val FRAMES = 12
    const val FRAME_RATE = 30
    const val MIDDLE_SLOT = 6L
    const val OVERLAY_ARGB = 0xFFF0F0F0.toInt()
    val FILL_ARGB = ArgbColor(0xFF3080C0)
    const val MID_SIGMA = 0.05f
    const val UNEVEN_SIGMA = 0.07f
    const val MAX_CODE = 255.0
    const val RGBA = 4
    const val BYTE_MASK = 0xFF

    const val DRAWN_CODES = 2.0

    const val SHARP_SPREAD = 40.0

    val LIGHT = Rgb(220, 220, 220)
    val DARK = Rgb(40, 40, 40)

    val VIGNETTE_POINTS = listOf(0.5 to 0.5, 0.15 to 0.5, 0.2 to 0.2, 0.03 to 0.05)

    val CONTAINED_POINTS = listOf(0.5 to 0.5, 0.15 to 0.5, 0.08 to 0.3, 0.9 to 0.7)

    val KEPT_POINT = 0.1 to 0.2

    val KEPT_NITS = floatArrayOf(120f, 180f, 75f)

    val KEPT_TOP = floatArrayOf(170f, 60f, 20f)
    val KEPT_BOTTOM = floatArrayOf(20f, 70f, 160f)

    const val HDR_SIDE = 256

    const val KEPT_TOLERANCE = 0.06f

    const val NITS_FLOOR = 1.5f
  }
}
