package dev.jordond.filmstrip.webcodecs

import dev.jordond.filmstrip.ComponentRegistry
import dev.jordond.filmstrip.Filmstrip
import dev.jordond.filmstrip.codec.AudioCodec
import dev.jordond.filmstrip.codec.Bitrate
import dev.jordond.filmstrip.codec.VideoCodec
import dev.jordond.filmstrip.edit.AudioSpec
import dev.jordond.filmstrip.edit.Clip
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.LayerPlacement
import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.edit.Track
import dev.jordond.filmstrip.edit.Transition
import dev.jordond.filmstrip.edit.TransitionKind
import dev.jordond.filmstrip.edit.outputSlotTime
import dev.jordond.filmstrip.effect.EffectId
import dev.jordond.filmstrip.effect.EffectResolution
import dev.jordond.filmstrip.effect.EffectResolver
import dev.jordond.filmstrip.effect.EffectSpec
import dev.jordond.filmstrip.effect.FULL_SHUTTER
import dev.jordond.filmstrip.effect.PlatformEffect
import dev.jordond.filmstrip.effect.WebGlPass
import dev.jordond.filmstrip.effects.BuiltInEffectResolver
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.export.ExportStatus
import dev.jordond.filmstrip.export.VideoRate
import dev.jordond.filmstrip.geometry.NormalizedRect
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media.MediaSink
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.transform.internal.MotionField
import dev.jordond.filmstrip.transform.internal.MotionFigures
import dev.jordond.filmstrip.transform.internal.MotionLuma
import dev.jordond.filmstrip.transform.internal.ResolveResult
import dev.jordond.filmstrip.transform.internal.SHUTTER_TAPS
import dev.jordond.filmstrip.transform.internal.dissolvedCode
import dev.jordond.filmstrip.transform.internal.motionField
import dev.jordond.filmstrip.transform.internal.motionSizeOf
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedComposition
import dev.jordond.filmstrip.transform.internal.shutterScale
import dev.jordond.filmstrip.transform.internal.transitionProgressAt
import dev.jordond.filmstrip.webcodecs.internal.BrowserExportEngine
import dev.jordond.filmstrip.webcodecs.internal.BrowserProber
import dev.jordond.filmstrip.webcodecs.internal.preview.BrowserPreview
import dev.jordond.filmstrip.webcodecs.internal.preview.PreviewFrame
import dev.jordond.filmstrip.webcodecs.internal.preview.toBrowserPreview
import io.kotest.assertions.withClue
import io.kotest.matchers.doubles.shouldBeGreaterThan
import io.kotest.matchers.doubles.shouldBeLessThan
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import kotlin.math.abs
import kotlin.math.floor
import kotlin.random.Random
import kotlin.test.Test
import kotlin.time.Duration

class BrowserShutterMediaTest {
  @Test
  fun aMovingFrameSmearsAlongTheSharedField() =
    runTest {
      assertSmears(movingClip())
    }

  @Test
  fun aFrameStoredOnItsSideSmearsTheWayItIsShown() =
    runTest {
      assertSmears(movingClip(rotation = 90))
    }

  @Test
  fun theFirstFrameOfATrimmedClipStaysSharp() =
    runTest {
      val source = movingClip()
      val trim = TimeRange(slotTime(4), slotTime(10))

      val smeared = shots(edit(Clip(source, trim, effects = listOf(Smear))), 0, 1)
      val sharp = shots(edit(Clip(source, trim)), 0, 1)

      differenceOf(smeared[0], sharp[0]) shouldBe 0.0
      differenceOf(smeared[1], sharp[1]) shouldBeGreaterThan SMEARED
    }

  @Test
  fun aFrameAfterACutInTheFootageStaysSharp() =
    runTest {
      val source = movingClip(cutAt = SLOT)

      val smeared = shots(edit(Clip(source, effects = listOf(Smear))), SLOT, SLOT + 1)
      val sharp = shots(edit(Clip(source)), SLOT, SLOT + 1)

      differenceOf(smeared[0], sharp[0]) shouldBeLessThan SAME
      differenceOf(smeared[1], sharp[1]) shouldBeGreaterThan SMEARED
    }

  @Test
  fun footageThatStandsStillStaysSharp() =
    runTest {
      val source = movingClip(dx = 0f, dy = 0f)

      val smeared = shots(edit(Clip(source, effects = listOf(Smear))), SLOT).single()
      val sharp = shots(edit(Clip(source)), SLOT).single()

      differenceOf(smeared, sharp) shouldBeLessThan SAME
    }

  @Test
  fun slowerFootageSmearsInItsOwnTimeOnEverySlotThatShowsIt() =
    runTest {
      val source = movingClip(rate = FILM_RATE)
      val spec = ExportSpec(videoCodec = VideoCodec.H264, frameRate = RATE)

      val (first, again) = shots(edit(Clip(source, effects = listOf(Smear))), 7, 8, spec = spec)
      val (before, sharp, held) = shots(edit(Clip(source)), 6, 7, 8, spec = spec)

      withClue("both slots show one frame of the source") { differenceOf(sharp, held) shouldBe 0.0 }
      differenceOf(first, again) shouldBe 0.0
      val scale = shutterScale(FULL_SHUTTER, outputSlotTime(6, FILM_RATE), outputSlotTime(5, FILM_RATE))
      differenceOf(first, smearedAs(before, sharp, scale)) shouldBeLessThan CLOSE
    }

  @Test
  fun playingShowsWhatSeekingShows() =
    runTest {
      val composition = edit(Clip(movingClip(frames = 20), effects = listOf(Smear)))
      val playing = previewOf(composition)
      val seeking = previewOf(composition)

      try {
        for (slot in 0 until 20) {
          playing.fillAhead(slotTime(slot))
          val played = playing.frameAt(slotTime(slot)).shouldNotBeNull()
          val sought = seeking.frameAt(slotTime(slot)).shouldNotBeNull()
          withClue("slot $slot") { differenceOf(played, sought) shouldBe 0.0 }
        }
        playing.readbackSamplerCount shouldBe 0
        val back = playing.frameAt(slotTime(SLOT)).shouldNotBeNull()
        differenceOf(back, seeking.frameAt(slotTime(SLOT)).shouldNotBeNull()) shouldBe 0.0
        playing.flush()
        playing.closedFrames shouldBe playing.openedFrames
      } finally {
        playing.release()
        seeking.release()
      }
    }

  @Test
  fun startingToPlayInTheMiddleShowsWhatSeekingShows() =
    runTest {
      val composition = edit(Clip(movingClip(), effects = listOf(Smear)))
      val playing = previewOf(composition)

      try {
        playing.fillAhead(slotTime(SLOT))
        val played = playing.frameAt(slotTime(SLOT)).shouldNotBeNull()

        playing.readbackSamplerCount shouldBe 0
        differenceOf(played, shots(composition, SLOT).single()) shouldBe 0.0
      } finally {
        playing.release()
      }
    }

  @Test
  fun anExportWritesWhatSeekingShows() =
    runTest {
      val source = movingClip()
      val composition = edit(Clip(source, effects = listOf(Smear)))

      val written = decodeFrames(exported(composition))
      val smeared = shots(composition, *READ_SLOTS)
      val sharp = shots(edit(Clip(source)), *READ_SLOTS)

      READ_SLOTS.forEachIndexed { index, slot ->
        withClue("slot $slot") {
          differenceOf(written[slot], smeared[index]) shouldBeLessThan
            differenceOf(written[slot], sharp[index]) * NEARER
        }
      }
    }

  @Test
  fun bothSidesOfADissolveSmear() =
    runTest {
      val first = movingClip()
      val second = movingClip(dx = -6f, dy = 4f, seed = 9)
      val fade = Transition(TransitionKind.Dissolve, slotTime(4))
      val composition =
        Composition(
          tracks =
            listOf(
              Track(
                listOf(
                  Clip(first, effects = listOf(Smear)),
                  Clip(second, effects = listOf(Smear)).withTransitionIn(fade),
                ),
              ),
            ),
          audio = AudioSpec.Remove,
        )
      val edge =
        resolved(composition)
          .tracks
          .first()
          .clips[1]
          .transitionIn
          .shouldNotBeNull()
      val at = edge.slots.first + 2

      val mixed = shots(composition, at.toInt()).single()
      val from = shots(edit(Clip(first, effects = listOf(Smear))), at.toInt()).single()
      val to = shots(edit(Clip(second, effects = listOf(Smear))), 2).single()

      val weight = transitionProgressAt(at, edge.slots, edge.easing)
      val expected =
        PreviewFrame(
          ByteArray(from.pixels.size) {
            dissolvedCode(from.pixels.code(it), to.pixels.code(it), weight).toByte()
          },
          from.size,
          Duration.ZERO,
        )
      differenceOf(mixed, expected) shouldBeLessThan CLOSE
    }

  @Test
  fun aLayerSmears() =
    runTest {
      val source = movingClip()
      val under = MediaSource.ofOwnedBytes(makeClip(WIDTH, HEIGHT, FRAMES, RATE))
      val whole = LayerPlacement(NormalizedRect(0f, 0f, 1f, 1f))
      val layered =
        Composition(
          tracks =
            listOf(
              Track(listOf(Clip(under))),
              Track(listOf(Clip(source, effects = listOf(Smear))), placement = whole),
            ),
          audio = AudioSpec.Remove,
        )

      val over = shots(layered, SLOT).single()
      val alone = shots(edit(Clip(source, effects = listOf(Smear))), SLOT).single()

      differenceOf(over, alone) shouldBeLessThan SAME
    }

  @Test
  fun aSwapThatAddsTheSmearSmearsWhatPlaybackAlreadyDecoded() =
    runTest {
      val source = movingClip()
      val smeared = edit(Clip(source, effects = listOf(Smear)))
      val sharp = edit(Clip(source))
      val preview = previewOf(sharp)

      try {
        preview.fillAhead(slotTime(SLOT))
        preview.frameAt(slotTime(SLOT)).shouldNotBeNull()
        preview.updateParameters(resolved(smeared), smeared) shouldBe true
        val paused = preview.frameAt(slotTime(SLOT)).shouldNotBeNull()
        preview.fillAhead(slotTime(SLOT + 1))
        val played = preview.frameAt(slotTime(SLOT + 1)).shouldNotBeNull()
        val expected = shots(smeared, SLOT, SLOT + 1)
        differenceOf(paused, expected.first()) shouldBe 0.0
        differenceOf(played, expected.last()) shouldBe 0.0
      } finally {
        preview.release()
      }
    }

  @Test
  fun aSwapThatDropsTheSmearShowsTheFootageSharp() =
    runTest {
      val source = movingClip()
      val smeared = edit(Clip(source, effects = listOf(Smear)))
      val sharp = edit(Clip(source))
      val preview = previewOf(smeared)

      try {
        preview.fillAhead(slotTime(SLOT))
        preview.frameAt(slotTime(SLOT)).shouldNotBeNull()
        preview.updateParameters(resolved(sharp), sharp) shouldBe true
        val shown = preview.frameAt(slotTime(SLOT)).shouldNotBeNull()
        differenceOf(shown, shots(sharp, SLOT).single()) shouldBe 0.0

        preview.updateParameters(resolved(smeared), smeared) shouldBe true
        val back = preview.frameAt(slotTime(SLOT)).shouldNotBeNull()
        differenceOf(back, shots(smeared, SLOT).single()) shouldBe 0.0
      } finally {
        preview.release()
      }
    }

  private suspend fun assertSmears(source: MediaSource) {
    val smeared = shots(edit(Clip(source, effects = listOf(Smear))), SLOT).single()
    val (before, sharp) = shots(edit(Clip(source)), SLOT - 1, SLOT)
    val scale = shutterScale(FULL_SHUTTER, slotTime(SLOT), slotTime(SLOT - 1))
    val expected = smearedAs(before, sharp, scale)

    withClue("the fixture smears too little to read") { differenceOf(sharp, expected) shouldBeGreaterThan SMEARED }
    differenceOf(smeared, expected) shouldBeLessThan CLOSE
  }

  private fun smearedAs(
    before: PreviewFrame,
    sharp: PreviewFrame,
    scale: Double,
  ): PreviewFrame {
    val field = motionField(lumaOf(before), lumaOf(sharp))
    val (width, height) = sharp.size.let { it.width to it.height }
    val out = ByteArray(sharp.pixels.size) { -1 }
    for (y in 0 until height) {
      for (x in 0 until width) {
        val across = (x + 0.5) / width
        val down = (y + 0.5) / height
        val dx = field.read(field.x, across, down) * scale
        val dy = field.read(field.y, across, down) * scale
        for (channel in 0 until RGB) {
          var sum = 0.0
          for (tap in 0 until SHUTTER_TAPS) {
            val along = tap / (SHUTTER_TAPS - 1.0) - 0.5
            sum +=
              bilinear(width, height, (across + dx * along) * width - 0.5, (down + dy * along) * height - 0.5) {
                sharp.pixels.code(it * CHANNELS + channel).toDouble()
              }
          }
          out[(y * width + x) * CHANNELS + channel] = (sum / SHUTTER_TAPS + 0.5).toInt().toByte()
        }
      }
    }
    return PreviewFrame(out, sharp.size, sharp.presentationTime)
  }

  private fun MotionField.read(
    plane: FloatArray,
    across: Double,
    down: Double,
  ): Double = bilinear(width, height, across * width - 0.5, down * height - 0.5) { plane[it].toDouble() }

  private fun bilinear(
    width: Int,
    height: Int,
    x: Double,
    y: Double,
    at: (Int) -> Double,
  ): Double {
    val column = x.coerceIn(0.0, width - 1.0)
    val row = y.coerceIn(0.0, height - 1.0)
    val left = floor(column).toInt()
    val top = floor(row).toInt()
    val right = minOf(left + 1, width - 1)
    val bottom = minOf(top + 1, height - 1)
    val upper = at(top * width + left) * (1 - (column - left)) + at(top * width + right) * (column - left)
    val lower = at(bottom * width + left) * (1 - (column - left)) + at(bottom * width + right) * (column - left)
    return upper * (1 - (row - top)) + lower * (row - top)
  }

  private fun lumaOf(frame: PreviewFrame): MotionLuma {
    val grid = motionSizeOf(frame.size)
    val cell = frame.size.width / grid.width
    val codes =
      FloatArray(grid.width * grid.height) { index ->
        var sum = 0f
        for (y in index / grid.width * cell until (index / grid.width + 1) * cell) {
          for (x in index % grid.width * cell until (index % grid.width + 1) * cell) {
            MotionFigures.LUMA.forEachIndexed { channel, weight ->
              sum += weight * frame.pixels.code((y * frame.size.width + x) * CHANNELS + channel)
            }
          }
        }
        sum / (cell * cell)
      }
    return MotionLuma(grid.width, grid.height, codes)
  }

  private fun differenceOf(
    first: PreviewFrame,
    second: PreviewFrame,
  ): Double {
    first.size shouldBe second.size
    return first.pixels.indices.sumOf { abs(first.pixels.code(it) - second.pixels.code(it)).toDouble() } /
      (first.size.width * first.size.height * RGB)
  }

  private fun differenceOf(
    written: OutputFrame,
    shown: PreviewFrame,
  ): Double {
    Size(written.width, written.height) shouldBe shown.size
    var sum = 0.0
    for (y in 0 until written.height) {
      for (x in 0 until written.width) {
        val across = (x + 0.5) / written.width
        val down = (y + 0.5) / written.height
        val (a, b) = written.at(across, down) to shown.at(across, down)
        sum += abs(a.red - b.red) + abs(a.green - b.green) + abs(a.blue - b.blue)
      }
    }
    return sum / (written.width * written.height * RGB)
  }

  private suspend fun shots(
    composition: Composition,
    vararg slots: Int,
    spec: ExportSpec = SPEC,
  ): List<PreviewFrame> {
    val preview = previewOf(composition, spec)
    try {
      return slots.map { preview.frameAt(slotTime(it)).shouldNotBeNull() }
    } finally {
      preview.release()
    }
  }

  private suspend fun previewOf(
    composition: Composition,
    spec: ExportSpec = SPEC,
  ): BrowserPreview = resolved(composition, spec).toBrowserPreview(composition)

  private suspend fun resolved(
    composition: Composition,
    spec: ExportSpec = SPEC,
  ): ResolvedComposition =
    smearEngine()
      .resolve(composition, spec)
      .shouldBeInstanceOf<ResolveResult.Resolved>()
      .composition

  private fun smearEngine(): BrowserExportEngine =
    BrowserExportEngine(
      ComponentRegistry
        .Builder()
        .addEffectResolver(SmearResolver)
        .addEffectResolver(BuiltInEffectResolver())
        .build(),
      BrowserProber(),
    )

  private suspend fun exported(composition: Composition): MediaSource {
    val filmstrip =
      Filmstrip {
        webCodecsBackend()
        addEffectResolver(SmearResolver)
      }
    val statuses = filmstrip.export(planOf(filmstrip, composition, SHARP_SPEC), MediaSink.Uri("")).toList()
    return outputOf(statuses.filterIsInstance<ExportStatus.Success>().single())
  }

  private fun edit(clip: Clip): Composition =
    Composition(tracks = listOf(Track(listOf(clip))), audio = AudioSpec.Remove)

  private suspend fun movingClip(
    dx: Float = 7f,
    dy: Float = -5f,
    frames: Int = FRAMES,
    rate: FrameRate = RATE,
    rotation: Int = 0,
    cutAt: Int = Int.MAX_VALUE,
    seed: Int = 1,
  ): MediaSource {
    val tall = rotation == 90
    val pictures = listOf(Texture(seed), Texture(seed + 1))
    val bytes =
      makePixelClip(
        if (tall) HEIGHT else WIDTH,
        if (tall) WIDTH else HEIGHT,
        frames,
        rate,
        rotation = rotation,
      ) { index, x, y ->
        val picture = pictures[if (index < cutAt) 0 else 1]
        val value = picture.at(x - dx * index, y - dy * index)
        Rgb(value, value, value)
      }
    return MediaSource.ofOwnedBytes(bytes)
  }

  private class Texture(
    seed: Int,
  ) {
    private val grid = Random(seed).let { random -> DoubleArray(GRID * GRID) { random.nextDouble() } }

    fun at(
      x: Float,
      y: Float,
    ): Int = (40 + 170 * (0.4 * octave(x / 12.0, y / 12.0) + 0.6 * octave(x / 4.0, y / 4.0))).toInt()

    private fun octave(
      x: Double,
      y: Double,
    ): Double {
      val left = floor(x).toInt()
      val top = floor(y).toInt()
      val across = x - left
      val down = y - top
      val upper = knot(left, top) * (1 - across) + knot(left + 1, top) * across
      val lower = knot(left, top + 1) * (1 - across) + knot(left + 1, top + 1) * across
      return upper * (1 - down) + lower * down
    }

    private fun knot(
      x: Int,
      y: Int,
    ): Double = grid[y.mod(GRID) * GRID + x.mod(GRID)]
  }

  private data object Smear : EffectSpec {
    override val id: EffectId get() = EffectId("test.smear")

    override fun motionShutter(): Duration = FULL_SHUTTER
  }

  private companion object {
    val SmearResolver =
      EffectResolver { spec, _, _ ->
        val still = FloatArray(16) { if (it % 5 == 0) 1f else 0f }
        if (spec is Smear) {
          EffectResolution.Resolved(PlatformEffect(WebGlPass("test.smear", mapOf("uColorMatrix" to still))))
        } else {
          null
        }
      }
    val SPEC = ExportSpec(videoCodec = VideoCodec.H264, audioCodec = AudioCodec.None)
    val SHARP_SPEC = SPEC.withVideoRate(VideoRate.Fixed(Bitrate.mbps(20)))
    val RATE = FrameRate.of(30)
    val FILM_RATE = FrameRate.of(24)
    const val WIDTH = 384
    const val HEIGHT = 216
    const val FRAMES = 12
    const val SLOT = 6
    val READ_SLOTS = intArrayOf(1, SLOT, FRAMES - 1)
    const val GRID = 64
    const val RGB = 3
    const val CHANNELS = 4
    const val SMEARED = 2.0
    const val CLOSE = 0.6
    const val SAME = 0.3
    const val NEARER = 0.75

    fun slotTime(slot: Int): Duration = outputSlotTime(slot.toLong(), RATE)

    fun ByteArray.code(index: Int): Int = this[index].toInt() and 0xFF
  }
}
