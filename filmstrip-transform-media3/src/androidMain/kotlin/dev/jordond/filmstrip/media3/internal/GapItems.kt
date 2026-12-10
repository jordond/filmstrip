package dev.jordond.filmstrip.media3.internal

import androidx.media3.common.Effect
import androidx.media3.common.MediaItem
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.Effects
import dev.jordond.filmstrip.geometry.NormalizedRect
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedClip
import kotlin.time.Duration

internal fun Lowering.imageRate(
  rate: FrameRate,
  endsSequence: Boolean,
): Int = rate.wholeRateAtOrAbove * if (holdsSlots && endsSequence) LANE_END_IMAGE_RATE else 1

internal fun Lowering.gapItem(
  length: Duration,
  rate: FrameRate,
  placed: PictureSlots,
  layered: Boolean,
  endsSequence: Boolean = false,
): EditedMediaItem =
  gapFrameItem(
    length,
    imageRate(rate, endsSequence),
    listOfNotNull(placedUnlessHeld(placed), wrapper.wrap(gapPlacement)) + tail(layered),
  )

internal fun Lowering.placedUnlessHeld(placed: PictureSlots?): Effect? =
  if (holdsSlots) null else placed?.let(wrapper::wrap)

internal fun Lowering.heldTailItem(
  clip: ResolvedClip,
  length: Duration,
  rate: FrameRate,
  startsAt: Duration,
  layered: Boolean,
  holder: HeldFrame,
): EditedMediaItem =
  gapFrameItem(
    length,
    imageRate(rate, endsSequence = true),
    listOf(
      wrapper.wrap(SlotHold(startsAt.inWholeMicroseconds, emptyList(), slotRepeatToleranceUs(rate), holder, false)),
    ) +
      clip.clipVideoEffects(
        fillUnder(layered),
        plan.output.size,
        wrapper,
        bounds.sdPrimariesOf(clip),
        plan.hdrTransfer,
      ) +
      tail(layered),
  )

internal val Lowering.gapPlacement: PlacedFrame get() = PlacedFrame(NormalizedRect.Full, plan.output.size)

internal fun gapFrameItem(
  length: Duration,
  frameRate: Int,
  videoEffects: List<Effect>,
): EditedMediaItem {
  val mediaItem =
    MediaItem
      .Builder()
      .setMediaId(GAP_MEDIA_ID)
      .setUri(GAP_FRAME_URI)
      .setMimeType(GAP_FRAME_MIME)
      .setImageDurationMs(length.heldMilliseconds())
      .build()
  return EditedMediaItem
    .Builder(mediaItem)
    .setRemoveAudio(true)
    .setDurationUs(length.inWholeMicroseconds)
    .setFrameRate(frameRate)
    .setEffects(Effects(emptyList(), videoEffects))
    .build()
}

internal fun Duration.heldMilliseconds(): Long =
  ((inWholeMicroseconds + MICROS_PER_MILLISECOND / 2) / MICROS_PER_MILLISECOND).coerceAtLeast(1)

internal const val GAP_MEDIA_ID = "filmstrip:gap"

internal val EditedMediaItem.isGap: Boolean
  get() = mediaItem.localConfiguration == null || mediaItem.mediaId == GAP_MEDIA_ID

private const val GAP_FRAME_URI =
  "data:image/png;base64," +
    "iVBORw0KGgoAAAANSUhEUgAAABAAAAAQCAYAAAAf8/9hAAAAEklEQVR42mNgGAWjYBSMAggAAAQQAAGvRYgsAAAAAElFTkSuQmCC"

internal const val IMAGE_MIME_PREFIX = "image/"

internal const val GAP_FRAME_MIME = "${IMAGE_MIME_PREFIX}png"

private const val MICROS_PER_MILLISECOND = 1000L

internal const val LANE_SKIP_AFTER_US = 3L

internal const val LANE_LEAD_US = 2L

internal const val LANE_END_IMAGE_RATE = 2
