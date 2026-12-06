package dev.jordond.filmstrip.media3.internal

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.transformer.EditedMediaItem
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media3.internal.bounds.FrameBounds
import io.kotest.matchers.collections.shouldNotBeEmpty
import io.kotest.matchers.longs.shouldBeLessThanOrEqual
import io.kotest.matchers.shouldBe
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkAll
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.microseconds
import kotlin.time.Duration.Companion.seconds

class ClipPastProbedLengthTest {
  private val rate = FrameRate.of(SOURCE_RATE)
  private val clip = resolvedClip(SOURCE_RATE, PROBED, sourceLength = PROBED)
  private val composition = resolvedTrack(listOf(clip), frameRate = rate)
  private val bounds =
    FrameBounds(
      List(SAMPLES) { (it * MICROS_PER_SECOND / SOURCE_RATE).microseconds },
      TRACK_END,
    )

  @BeforeTest
  fun stubAndroid() {
    mockkStatic(Uri::class)
    every { Uri.fromFile(any()) } returns mockk(relaxed = true)
    every { Uri.parse(any()) } returns mockk(relaxed = true)
  }

  @AfterTest
  fun releaseAndroid() {
    unmockkAll()
  }

  @Test
  fun `a preview lays a clip whose last frame ends past the probed length`() {
    val items =
      composition
        .toMedia3PreviewOnDeviceRoute(readsOf(listOf(clip), bounds))
        .composition.sequences
        .flatMap { it.editedMediaItems }

    items.shouldNotBeEmpty()
    items.forEach { it.shouldClipWithinItsDuration() }
  }

  @Test
  fun `an export lays a clip whose last frame ends past the probed length`() {
    val items =
      composition
        .toMedia3OnDeviceRoute(
          readsOf(listOf(clip), bounds),
        ).sequences
        .flatMap { it.editedMediaItems }

    items.shouldNotBeEmpty()
    items.forEach { it.shouldClipWithinItsDuration() }
  }

  @Test
  fun `the item decodes to the end of the last frame and runs as long as it`() {
    val item =
      composition
        .toMedia3OnDeviceRoute(readsOf(listOf(clip), bounds))
        .sequences
        .first()
        .editedMediaItems
        .single()

    item.mediaItem.clippingConfiguration.endPositionUs shouldBe TRACK_END.inWholeMicroseconds
    item.durationUs shouldBe TRACK_END.inWholeMicroseconds
  }

  @Test
  fun `a clip whose frames end inside the probed length keeps the probed length`() {
    val longer = resolvedClip(SOURCE_RATE, PROBED, sourceLength = 9.seconds)
    val item =
      resolvedTrack(listOf(longer), frameRate = rate)
        .toMedia3OnDeviceRoute(readsOf(listOf(longer), bounds))
        .sequences
        .first()
        .editedMediaItems
        .single()

    item.durationUs shouldBe 9.seconds.inWholeMicroseconds
  }

  @Test
  fun `the exported item runs for the slots the clip covers`() {
    val item =
      composition
        .toMedia3OnDeviceRoute(readsOf(listOf(clip), bounds))
        .sequences
        .first()
        .editedMediaItems
        .single()

    item.presentationDurationUs shouldBe checkNotNull(ShownFrames.of(clip, bounds, rate)).lengthUs
  }

  @Test
  fun `a clip whose last frame ends on the probed length keeps the probed length`() {
    val item =
      composition
        .toMedia3OnDeviceRoute(readsOf(listOf(clip), FrameBounds(bounds.samples, PROBED)))
        .sequences
        .first()
        .editedMediaItems
        .single()

    item.mediaItem.clippingConfiguration.endPositionUs shouldBe PROBED.inWholeMicroseconds
    item.durationUs shouldBe PROBED.inWholeMicroseconds
  }

  @Test
  fun `a source with no probed length names no duration`() {
    val unknown = resolvedClip(SOURCE_RATE, PROBED, sourceLength = Duration.ZERO)
    val item =
      resolvedTrack(listOf(unknown), frameRate = rate)
        .toMedia3OnDeviceRoute(readsOf(listOf(unknown), bounds))
        .sequences
        .first()
        .editedMediaItems
        .single()

    item.durationUs shouldBe C.TIME_UNSET
  }

  private fun EditedMediaItem.shouldClipWithinItsDuration() {
    mediaItem.clippingConfiguration.endPositionUs shouldBeLessThanOrEqual durationUs
  }

  private companion object {
    const val SOURCE_RATE = 60
    const val SAMPLES = 480
    const val MICROS_PER_SECOND = 1_000_000L
    val PROBED = 8_078_466.microseconds
    val TRACK_END = 8_078_600.microseconds
  }
}
