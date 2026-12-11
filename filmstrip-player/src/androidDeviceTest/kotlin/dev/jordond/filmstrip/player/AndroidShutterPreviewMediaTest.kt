package dev.jordond.filmstrip.player

import android.graphics.Bitmap
import android.graphics.Color
import android.os.Handler
import androidx.media3.common.Player
import androidx.media3.effect.RgbMatrix
import dev.jordond.filmstrip.VideoPipeline
import dev.jordond.filmstrip.codec.Bitrate
import dev.jordond.filmstrip.edit.Clip
import dev.jordond.filmstrip.edit.ClipSpeed
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.LayerPlacement
import dev.jordond.filmstrip.edit.SpeedPoint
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
import dev.jordond.filmstrip.effects.color.Brightness
import dev.jordond.filmstrip.effects.geometry.KenBurns
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.export.VideoRate
import dev.jordond.filmstrip.geometry.NormalizedRect
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media.FrameResult
import dev.jordond.filmstrip.media.ImageSource
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.motion.Easing
import dev.jordond.filmstrip.player.contract.asTestFrame
import dev.jordond.filmstrip.player.contract.awaitComposition
import dev.jordond.filmstrip.player.contract.awaitContract
import dev.jordond.filmstrip.player.contract.awaitFrame
import dev.jordond.filmstrip.player.contract.contractTest
import dev.jordond.filmstrip.player.contract.withEngine
import dev.jordond.filmstrip.player.internal.thumbnail.Media3ThumbnailPlanner
import dev.jordond.filmstrip.player.internal.thumbnail.Media3ThumbnailSource
import dev.jordond.filmstrip.test.TestFrame
import dev.jordond.filmstrip.test.compareFrames
import dev.jordond.filmstrip.test.writeAtomically
import dev.jordond.filmstrip.thumbnail.ThumbnailRequest
import dev.jordond.filmstrip.thumbnail.ThumbnailSource
import io.kotest.assertions.withClue
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.doubles.shouldBeGreaterThan
import io.kotest.matchers.longs.shouldBeGreaterThanOrEqual
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import org.junit.Assume.assumeFalse
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.coroutines.resume
import kotlin.math.floor
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.fail
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

class AndroidShutterPreviewMediaTest {
  @Test
  fun aPausedSeekBlursTheFrameItLandsOn() = blursEverySeek()

  @Test
  fun aPausedSeekNeverShowsTheFrameItMeasuresFrom() =
    onSmearedSurface { rig, sharp ->
      rig.ready()
      val shown =
        SEEKS.filterNot { it - 1 in SEEKS }.flatMap { slot ->
          val before = listOf(rig.edit, sharp).map { androidExportFrame(it, timeOf(slot - 1)) }
          rig
            .picturesDuring { rig.seekAndSettle(slot) }
            .map { picture -> before.maxOf { compareFrames(it, picture).psnrDb } }
            .filter { it > TOLD_BY }
            .map { "the seek to slot $slot showed the slot before it, at $it dB" }
        }
      withClue(shown.joinToString("\n")) { shown.shouldBeEmpty() }
    }

  @Test
  fun aPausedSeekBlursOnAClipThatSpeedsUp() = blursOnARamp(0.75, 1.75)

  @Test
  fun aPausedSeekBlursOnAClipThatSlowsDown() = blursOnARamp(1.5, 0.5)

  @Test
  fun aPausedSeekBlursFootageTwiceAsFastAsThePreview() = blursEverySeek(rate = 60)

  @Test
  fun aPausedSeekBlursSlowedFootage() =
    blursEverySeek(
      ClipSpeed.Constant(0.25),
      rate = SLOWED_RATE,
      close = if (contractPipeline() == VideoPipeline.SingleInput) CLOSE_FROM_ONE_FRAME_BACK else CLOSE,
    )

  @Test
  fun aScrubBlursTheFrameItLandsOn() =
    onSmearedSurface { rig, sharp ->
      rig.ready()
      rig.player.beginScrub()
      withClue("slot $SCRUBBED is no key frame") { rig.nearestSlotOf(SCRUBBED) shouldBe SCRUBBED }
      rig.seekAndSettle(SCRUBBED)
      missesOf(SCRUBBED, rig.view.copyPixels(FIXTURE_FRAME), rig.edit, sharp).shouldAllBeBlurred()

      rig.player.endScrub()
    }

  @Test
  fun aScrubThatSnapsToAKeyFrameEndsBlurred() =
    onSmearedSurface { rig, sharp ->
      rig.ready()
      assumeFalse("$OMX_ENCODER writes no sync sample at slot $KEY", exportVideoEncoder == OMX_ENCODER)
      withClue("slot $SNAPPED snaps to a key frame past the first one") { rig.nearestSlotOf(SNAPPED) shouldBe KEY }
      val seeks = rig.seeksCompleted
      rig.player.beginScrub()
      rig.player.seekTo(rig.slotTime(SNAPPED), SeekAccuracy.Nearest)
      awaitOrFail("the scrub to slot $SNAPPED to land") { rig.seeksCompleted > seeks }
      rig.settle(KEY)

      rig.player.endScrub()
      rig.settle(SNAPPED)

      missesOf(SNAPPED, rig.view.copyPixels(FIXTURE_FRAME), rig.edit, sharp).shouldAllBeBlurred()
    }

  @Test
  fun aPlayAfterAPausedSeekStartsOnItsSlot() =
    onSmearedSurface { rig, _ ->
      rig.ready()
      for (slot in SEEKS) {
        rig.seekAndSettle(slot)
        val player = checkNotNull(rig.engine.player)
        val handler = Handler(player.applicationLooper)
        val reads = CopyOnWriteArrayList<Long>()
        val listener =
          object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) {
              if (isPlaying) reads += player.currentPosition
            }
          }
        handler.post { player.addListener(listener) }
        rig.engine.frameLog.start()
        rig.player.play()
        awaitOrFail("the player to start from slot $slot") { reads.isNotEmpty() }
        delay(PLAYED)
        rig.player.pause()
        delay(SETTLE)
        val drawn =
          rig.engine.frameLog
            .stop()
            .frames
            .map { rig.slotOf(it) }
        handler.post { player.removeListener(listener) }

        withClue("the play from slot $slot started at $reads ms and drew $drawn") {
          reads.first() shouldBeGreaterThanOrEqual rig.slotTime(slot).inWholeMilliseconds
          drawn.filter { it < slot }.shouldBeEmpty()
        }
      }
    }

  @Test
  fun aPausedSeekBlursAClipUnderALayer() =
    blursEveryMixedSeek { source, shutter -> layeredEditOf(source, under = shutter, over = null, INSET_LAYER) }

  @Test
  fun aPausedSeekBlursALayer() =
    blursEveryMixedSeek { source, shutter -> layeredEditOf(source, under = null, over = shutter, WIDE_LAYER) }

  @Test
  fun aPausedSeekBlursAClipAndTheLayerOverIt() =
    blursEveryMixedSeek { source, shutter -> layeredEditOf(source, under = shutter, over = shutter, INSET_LAYER) }

  @Test
  fun aPausedSeekBlursAcrossADissolve() = blursEveryMixedSeek(::dissolvedEditOf)

  @Test
  fun aPlayAfterAPausedSeekOpensOnTheFramesOfTheExport() =
    onSmearedSurface { rig, sharp ->
      rig.ready()
      val misses =
        PLAYS.flatMap { slot ->
          rig.seekAndSettle(slot)
          val shown =
            rig.picturesDuring {
              rig.player.play()
              delay(OPENING)
              rig.player.pause()
            }
          val slots = (slot - 2)..(slot + SLOTS_READ)
          val blurred = slots.map { androidExportFrame(rig.edit, timeOf(it)) }
          val plain = slots.map { androidExportFrame(sharp, timeOf(it)) }
          shown.take(PICTURES_READ).mapNotNull { picture ->
            val reads = blurred.map { compareFrames(it, picture).psnrDb }
            val nearest = slots.first + reads.indexOf(reads.max())
            val sharpest = plain.maxOf { compareFrames(it, picture).psnrDb }
            "the play from slot $slot showed slot $nearest at ${reads.max()} dB, and a sharp one at $sharpest dB"
              .takeUnless { nearest >= slot && reads.max() > CLOSE_IN_PLAY && reads.max() > sharpest + CLOSER }
          }
        }
      withClue(misses.joinToString("\n")) { misses.shouldBeEmpty() }
    }

  @Test
  fun aLookToggledOnWhilePausedNeverShowsTheSharpFrame() =
    onSmearedSurface { rig, sharp ->
      rig.ready()
      val bright = sharp.withEffects(listOf(Brightness(BRIGHTER)))
      val plain = androidExportFrame(sharp, timeOf(TOGGLED))
      val blurred = androidExportFrame(rig.edit, timeOf(TOGGLED))
      repeat(TOGGLES) {
        rig.engine.awaitComposition(bright).shouldBeInstanceOf<SetCompositionResult.Success>()
        rig.seekAndSettle(TOGGLED)

        val shown =
          rig.picturesDuring {
            rig.engine.awaitComposition(rig.edit).shouldBeInstanceOf<SetCompositionResult.Success>()
            delay(REBUILD)
          }

        val flashes =
          shown.filter { compareFrames(plain, it).psnrDb > maxOf(FLASH, compareFrames(blurred, it).psnrDb) }
        withClue("the rebuild showed the sharp frame in ${flashes.size} of ${shown.size} pictures") {
          flashes.shouldBeEmpty()
        }
      }
      missesOf(TOGGLED, rig.view.copyPixels(FIXTURE_FRAME), rig.edit, sharp).shouldAllBeBlurred()
    }

  @Test
  fun aLookToggledOnWhilePausedBlursTheStandingFrame() =
    onSmearedSurface { rig, sharp ->
      rig.ready()
      rig.engine.awaitComposition(sharp).shouldBeInstanceOf<SetCompositionResult.Success>()
      rig.seekAndSettle(TOGGLED)
      withClue("the standing frame is sharp before the look goes on") {
        missesOf(TOGGLED, rig.view.copyPixels(FIXTURE_FRAME), sharp, rig.edit).shouldBeEmpty()
      }

      rig.engine.awaitComposition(rig.edit).shouldBeInstanceOf<SetCompositionResult.Success>()
      delay(REBUILD)

      missesOf(TOGGLED, rig.view.copyPixels(FIXTURE_FRAME), rig.edit, sharp).shouldAllBeBlurred()
    }

  @Test
  fun aSurfaceHandedBackWhilePausedIsBlurred() =
    onSmearedSurface { rig, sharp ->
      rig.ready()
      rig.seekAndSettle(TOGGLED)
      rig.reattach()

      missesOf(TOGGLED, rig.view.copyPixels(FIXTURE_FRAME), rig.edit, sharp).shouldAllBeBlurred()
    }

  @Test
  fun aFrameReadBackIsBlurred() =
    contractTest(BODY_BUDGET) { scope ->
      val source = movingClip()
      val smeared = editOf(source, FULL_SHUTTER)
      val sharp = editOf(source, shutter = null)
      val engine = AndroidClipParity.createEngine(scope)
      withEngine(engine) { recorder ->
        engine.setQualityPolicy(PreviewQualityPolicy.Full)
        engine.awaitComposition(smeared).shouldBeInstanceOf<SetCompositionResult.Success>()
        awaitContract("the edit to be presentable") { recorder.lastState.hasComposition }
        SEEKS
          .flatMap { slot -> missesOf(slot, engine.readback.awaitFrame(timeOf(slot)).asTestFrame(), smeared, sharp) }
          .shouldAllBeBlurred()
      }
    }

  @Test
  fun aPreciseThumbnailIsBlurred() =
    contractTest(BODY_BUDGET) { scope ->
      val source = movingClip()
      val smeared = editOf(source, FULL_SHUTTER)
      val sharp = editOf(source, shutter = null)
      val thumbnails =
        Media3ThumbnailSource(
          scope,
          contractContext(),
          Media3ThumbnailPlanner(CONTRACT_COMPONENTS, routes = contractRoutes()),
        )
      val misses =
        SEEKS.flatMap { slot ->
          val request =
            ThumbnailRequest(smeared, timeOf(slot), FIXTURE_FRAME.height, effectsRevision = 1L, precise = true)
          val image = thumbnails.awaitThumbnail(request).image
          try {
            missesOf(slot, TestFrame(image.toRgba8888(), Size(image.widthPx, image.heightPx)), smeared, sharp)
          } finally {
            image.close()
          }
        }
      misses.shouldAllBeBlurred()
    }

  private fun blursOnARamp(
    from: Double,
    to: Double,
  ) = blursEverySeek(ClipSpeed.Ramp(listOf(SpeedPoint(500.milliseconds, from), SpeedPoint(1500.milliseconds, to))))

  private fun blursEverySeek(
    speed: ClipSpeed = ClipSpeed.Normal,
    rate: Int = FIXTURE_FRAME_RATE,
    close: Double = CLOSE,
  ) = onSmearedSurface(speed, rate) { rig, sharp ->
    rig.ready()
    val misses =
      (if (rate == FIXTURE_FRAME_RATE) SEEKS else SEEKS_PAST_LEAD).flatMap { slot ->
        rig.seekAndSettle(slot)
        missesOf(slot, rig.view.copyPixels(FIXTURE_FRAME), rig.edit, sharp, close)
      }
    misses.shouldAllBeBlurred()
  }

  private fun blursEveryMixedSeek(editOf: (source: MediaSource, shutter: Duration?) -> Composition) {
    assumeTwoClipsMix()
    onSmearedEdit(editOf) { rig, sharp ->
      rig.ready()
      val misses =
        MIXED_SEEKS.flatMap { slot ->
          rig.seekAndSettle(slot)
          missesOf(slot, rig.view.copyPixels(FIXTURE_FRAME), rig.edit, sharp)
        }
      misses.shouldAllBeBlurred()
    }
  }

  private fun onSmearedSurface(
    speed: ClipSpeed = ClipSpeed.Normal,
    rate: Int = FIXTURE_FRAME_RATE,
    body: suspend CoroutineScope.(rig: HeldRig, sharp: Composition) -> Unit,
  ) = onSmearedEdit(
    editOf = { source, shutter -> editOf(source, shutter, speed, openingFor(rate)) },
    sourceOf = { movingClip(rate, if (rate == SLOWED_RATE) LENGTH / 4 else LENGTH) },
    body = body,
  )

  private fun onSmearedEdit(
    editOf: (source: MediaSource, shutter: Duration?) -> Composition,
    sourceOf: suspend () -> MediaSource = { movingClip() },
    body: suspend CoroutineScope.(rig: HeldRig, sharp: Composition) -> Unit,
  ) {
    var sharp: Composition? = null
    return onHeldSurfaceOf(
      Case.Full,
      editOf = { source, effects ->
        sharp = editOf(source, null)
        editOf(source, FULL_SHUTTER).withEffects(effects)
      },
      sourceOf = sourceOf,
    ) { rig -> body(rig, checkNotNull(sharp)) }
  }

  private fun layeredEditOf(
    source: MediaSource,
    under: Duration?,
    over: Duration?,
    rect: NormalizedRect,
  ): Composition =
    Composition(
      listOf(
        Track(listOf(Clip(source, effects = listOf(Smear(under))))),
        Track(
          listOf(Clip(source, TimeRange.of(Duration.ZERO, LAYERED), listOf(Smear(over)))),
          start = LEAD,
          placement = LayerPlacement(rect),
        ),
      ),
    )

  private fun dissolvedEditOf(
    source: MediaSource,
    shutter: Duration?,
  ): Composition {
    val clip = Clip(source, effects = listOf(Smear(shutter)))
    val dissolve = Transition(TransitionKind.Dissolve, DISSOLVE, Easing.Linear)
    return Composition(
      listOf(
        Track(
          listOf(
            clip.withTrim(TimeRange.of(Duration.ZERO, LENGTH / 2)),
            Clip(source, TimeRange.of(LEAD, LEAD + LENGTH / 2), listOf(Smear(shutter)), transitionIn = dissolve),
          ),
        ),
      ),
    )
  }

  private fun editOf(
    source: MediaSource,
    shutter: Duration?,
    speed: ClipSpeed = ClipSpeed.Normal,
    opening: List<Clip> = emptyList(),
  ): Composition = Composition(listOf(Track(opening + Clip(source, effects = listOf(Smear(shutter)), speed = speed))))

  private fun openingFor(rate: Int): List<Clip> =
    if (rate ==
      FIXTURE_FRAME_RATE
    ) {
      emptyList()
    } else {
      listOf(Clip(androidFixtureClip(), TimeRange.of(Duration.ZERO, LEAD)))
    }

  private suspend fun missesOf(
    slot: Int,
    shown: TestFrame,
    expected: Composition,
    other: Composition,
    close: Double = CLOSE,
  ): List<String> {
    val want = androidExportFrame(expected, timeOf(slot))
    val not = androidExportFrame(other, timeOf(slot))
    val apart = compareFrames(want, not).meanAbsoluteDifference
    withClue("slot $slot of a fixture that has to smear to be read") { apart shouldBeGreaterThan TOLD_APART }
    val near = compareFrames(want, shown)
    val far = compareFrames(not, shown)
    val reading = "slot $slot reads $near against the frame it should show, $far against the other, $apart apart"
    return listOf(reading).filterNot { near.psnrDb > close && near.psnrDb > far.psnrDb + CLOSER }
  }

  private fun List<String>.shouldAllBeBlurred() = withClue(joinToString("\n")) { shouldBeEmpty() }

  private fun timeOf(slot: Int): Duration = outputSlotTime(slot.toLong(), FrameRate.of(FIXTURE_FRAME_RATE))

  private suspend fun movingClip(
    rate: Int = FIXTURE_FRAME_RATE,
    length: Duration = LENGTH,
  ): MediaSource {
    val picture = File(contractContext().cacheDir, "shutter-picture.png")
    picture.writeAtomically { texture().compress(Bitmap.CompressFormat.PNG, 100, it) }
    val pan =
      KenBurns(
        NormalizedRect(0f, 0f, SHOWN, SHOWN),
        NormalizedRect(ACROSS, DOWN, ACROSS + SHOWN, DOWN + SHOWN),
        Easing.Linear,
      )
    val still = MediaSource.Image(ImageSource.ofPath(picture.path), length)
    val spec =
      ExportSpec(
        heightPx = FIXTURE_FRAME.height,
        frameRate = FrameRate.of(rate),
        videoRate = VideoRate.Fixed(Bitrate.mbps(20)),
      )
    val file = export(Composition(listOf(Track(listOf(Clip(still, effects = listOf(pan)))))), spec)
    return MediaSource.ofPath(file.path)
  }

  private fun texture(): Bitmap {
    val random = Random(1)
    val fine = DoubleArray(GRID * GRID) { random.nextDouble() }
    val pixels =
      IntArray(PICTURE.width * PICTURE.height) { index ->
        val x = index % PICTURE.width
        val y = index / PICTURE.width
        val shade = 0.4 * octave(fine, x / 12.0, y / 12.0) + 0.6 * octave(fine, x / 4.0, y / 4.0)
        val code = (128 + CONTRAST * (shade - 0.5)).toInt().coerceIn(16, 235)
        Color.rgb(code, code, code)
      }
    return Bitmap.createBitmap(pixels, PICTURE.width, PICTURE.height, Bitmap.Config.ARGB_8888)
  }

  private fun octave(
    grid: DoubleArray,
    x: Double,
    y: Double,
  ): Double {
    val left = floor(x).toInt()
    val top = floor(y).toInt()

    fun knot(
      column: Int,
      row: Int,
    ): Double = grid[row.mod(GRID) * GRID + column.mod(GRID)]
    val upper = knot(left, top) * (1 - (x - left)) + knot(left + 1, top) * (x - left)
    val lower = knot(left, top + 1) * (1 - (x - left)) + knot(left + 1, top + 1) * (x - left)
    return upper * (1 - (y - top)) + lower * (y - top)
  }

  private suspend fun ThumbnailSource.awaitThumbnail(request: ThumbnailRequest): FrameResult.Success =
    suspendCancellableCoroutine { continuation ->
      val handle =
        requestThumbnail(request) { result ->
          if (!continuation.isActive) return@requestThumbnail
          when (result) {
            is FrameResult.Success -> continuation.resume(result)
            is FrameResult.Failure -> continuation.resume(fail("the thumbnail failed: ${result.error.message}"))
          }
        }
      continuation.invokeOnCancellation { handle.cancel() }
    }

  private companion object {
    val SEEKS = listOf(40, 20, 21, 9, 8, 41)
    val MIXED_SEEKS = listOf(40, 22, 23, 20, 27, 25)
    val PLAYS = listOf(40, 20, 9)
    val OPENING = 400.milliseconds
    const val SLOTS_READ = 14
    const val PICTURES_READ = 3
    val INSET_LAYER = NormalizedRect(0.3f, 0.3f, 0.7f, 0.7f)
    val WIDE_LAYER = NormalizedRect(0.05f, 0.05f, 0.95f, 0.95f)
    val LAYERED = 1200.milliseconds
    val DISSOLVE = 400.milliseconds
    const val SLOWED_RATE = 120
    val SEEKS_PAST_LEAD = listOf(40, 20, 21, 19, 18, 41)
    const val SCRUBBED = 50
    const val KEY = 30
    const val SNAPPED = 33
    const val FLASH = 40.0
    val PLAYED = 500.milliseconds
    const val TOGGLED = 20
    const val TOGGLES = 4
    val REBUILD = 5.seconds
    val LENGTH = 2.seconds
    val LEAD = 500.milliseconds
    val PICTURE = Size(800, 450)
    const val SHOWN = 0.48f
    const val ACROSS = 0.52f
    const val DOWN = 0.4f
    const val GRID = 64
    const val CONTRAST = 170.0
    const val TOLD_APART = 1.0
    const val CLOSE = 44.0
    const val CLOSE_FROM_ONE_FRAME_BACK = 33.0
    const val CLOSE_IN_PLAY = 40.0
    const val CLOSER = 3.0
    const val TOLD_BY = 34.0
    val BODY_BUDGET = 6.minutes
  }
}

internal data class Smear(
  val shutter: Duration?,
) : EffectSpec {
  override val id: EffectId get() = EffectId("test.smear")

  override fun motionShutter(): Duration? = shutter
}

internal val SmearResolver =
  EffectResolver { spec, _, _ ->
    val still = FloatArray(16) { if (it % 5 == 0) 1f else 0f }
    if (spec is Smear) EffectResolution.Resolved(PlatformEffect(RgbMatrix { _, _ -> still })) else null
  }
