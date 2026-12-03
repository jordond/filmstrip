package dev.jordond.filmstrip.media3.internal

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.SpeedParameters
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.EditedMediaItemSequence
import androidx.media3.transformer.Effects
import dev.jordond.filmstrip.edit.outputSlotOf
import dev.jordond.filmstrip.edit.outputSlotTime
import dev.jordond.filmstrip.edit.outputSlotsOf
import dev.jordond.filmstrip.edit.sourceLengthOf
import dev.jordond.filmstrip.export.ExportPath
import dev.jordond.filmstrip.geometry.NormalizedRect
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media.MediaInfo
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.media.describe
import dev.jordond.filmstrip.media3.internal.bounds.AudioPreroll
import dev.jordond.filmstrip.media3.internal.bounds.ChosenTracks
import dev.jordond.filmstrip.media3.internal.bounds.Media3ClipReads
import dev.jordond.filmstrip.media3.internal.bounds.PictureGrade
import dev.jordond.filmstrip.media3.internal.fill.SolidPaint
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedClip
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedComposition
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedTrack
import dev.jordond.filmstrip.transform.internal.videoSlots
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

internal class Lowering(
  private val plan: ResolvedComposition,
  private val wrapper: EffectWrapper,
  private val bounds: Media3ClipReads,
  private val ownsAudioSpeed: Boolean,
  private val exactLengths: Boolean,
  private val liveGain: Boolean,
  private val writesEverySlot: Boolean = false,
  private val slotPin: SlotPin? = null,
  private val drawsFrames: Boolean = false,
) {
  fun gridSequence(track: ResolvedTrack): EditedMediaItemSequence? {
    val rate = plan.output.frameRate
    val builder = EditedMediaItemSequence.Builder(setOf(C.TRACK_TYPE_VIDEO))
    val leadSlots = outputSlotOf(track.start, rate)
    val lead = outputSlotTime(leadSlots, rate)
    if (lead > Duration.ZERO) builder.addItem(gapItem(lead, rate, PictureSlots(0L, 0L, leadSlots.toInt(), rate)))
    var at = if (lead > Duration.ZERO) lead.laidBy() else lead

    var laid = false
    track.clips.forEach { clip ->
      val slots = outputSlotsOf(clip.span, rate)
      if (slots.isEmpty()) return@forEach
      val length = outputSlotTime(slots.last + 1, rate) - outputSlotTime(slots.first, rate)
      val picture = clip.picture()
      val placed = PictureSlots(at.inWholeMicroseconds, slots.first, (slots.last + 1 - slots.first).toInt(), rate)
      when {
        picture != null -> {
          builder.addItem(clip.pictureItem(picture, length, removeAudio = true, removeVideo = false, placed))
          at += length.laidBy()
        }
        clip.info.video == null -> {
          builder.addItem(gapItem(length, rate, placed))
          at += length.laidBy()
        }
        else -> {
          builder.addItem(clip.gridItem(length, rate, at))
          at += length
        }
      }
      laid = true
    }
    return if (laid) builder.build() else null
  }

  private fun Duration.laidBy(): Duration = if (exactLengths) this else heldMilliseconds().milliseconds

  fun exactSequence(
    track: ResolvedTrack,
    trackTypes: Set<Int>,
  ): EditedMediaItemSequence? {
    if (trackTypes.isEmpty()) return null
    val removeAudio = C.TRACK_TYPE_AUDIO !in trackTypes
    val removeVideo = C.TRACK_TYPE_VIDEO !in trackTypes
    val builder = EditedMediaItemSequence.Builder(trackTypes)
    if (track.start > Duration.ZERO) builder.addGap(track.start.inWholeMicroseconds)

    val mixesAudio = track.clips.size > 1
    track.clips.forEach { clip ->
      val picture = clip.picture()
      when {
        removeVideo && (picture != null || clip.info.audio == null) -> {
          builder.addGap(clip.outputDuration.inWholeMicroseconds)
        }
        picture != null -> {
          builder.addItem(clip.pictureItem(picture, clip.outputDuration, removeAudio, removeVideo))
        }
        else -> {
          builder.addItem(clip.exactItem(removeAudio, removeVideo, mixesAudio))
        }
      }
    }
    return builder.build()
  }

  private fun gapItem(
    length: Duration,
    rate: FrameRate,
    placed: PictureSlots,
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
      .setFrameRate(rate.wholeRateAtOrAbove)
      .setEffects(Effects(emptyList(), listOf(wrapper.wrap(placed), wrapper.wrap(gapPlacement))))
      .build()
  }

  private val gapPlacement = PlacedFrame(NormalizedRect.Full, plan.output.size)

  private fun ResolvedClip.gridItem(
    length: Duration,
    rate: FrameRate,
    startsAt: Duration,
  ): EditedMediaItem {
    val shown = bounds[this]?.let { ShownFrames.of(this, it, rate) }
    val played = sourceLengthOf(length, steadyFactor)
    val opens = shown?.opens ?: start
    val closes = shown?.closes ?: if (end - start > played) start + played else end
    val pace = if (shown != null) SlotPace(shown, steadyFactor) else atSpeed(closes - opens, length)

    return EditedMediaItem
      .Builder(clipped(opens, closes, always = true))
      .setRemoveAudio(true)
      .apply {
        sourceDuration(info)
        pace?.let { setSpeed(SpeedParameters(it, true)) }
      }.setFrameRate(rate.wholeRateAtOrAbove)
      .setEffects(
        Effects(
          emptyList(),
          listOfNotNull(
            shown
              ?.takeIf {
                writesEverySlot && it.repeatsUs.isNotEmpty()
              }?.let {
                wrapper.wrap(
                  SlotRepeat(it.repeatsUs, startsAt.inWholeMicroseconds, slotRepeatToleranceUs(rate), slotPin),
                )
              },
          ) +
            clipVideoEffects(plan.fill, plan.output.size, wrapper, bounds.sdPrimariesOf(this), plan.hdrTransfer),
        ),
      ).build()
  }

  private fun ResolvedClip.exactItem(
    removeAudio: Boolean,
    removeVideo: Boolean,
    mixesAudio: Boolean,
  ): EditedMediaItem {
    if (ownsAudioSpeed && plan.path != ExportPath.Copy && removeVideo && !removeAudio) {
      return ownedAudioItem(mixesAudio)
    }
    return EditedMediaItem
      .Builder(clipped(start, copyEnd(removeVideo), always = speed.constantFactor != 1.0))
      .setRemoveAudio(removeAudio)
      .setRemoveVideo(removeVideo)
      .apply {
        sourceDuration(info)
        setFrameRate(plan.output.frameRate.wholeRateAtOrAbove)
        atSpeed(sourceDuration, outputDuration)?.let { setSpeed(SpeedParameters(it, true)) }
      }.setEffects(
        Effects(
          if (removeAudio) {
            emptyList()
          } else {
            listOfNotNull(
              AudioLengthPin(outputDuration, reportsLength = false).takeIf { speed.constantFactor != 1.0 },
            ) +
              clipAudioProcessors(mixesAudio, liveGain)
          },
          if (removeVideo) emptyList() else listOfNotNull(drawnSdHead()) + effects.toMedia3Effects().map(wrapper::wrap),
        ),
      ).build()
  }

  private fun ResolvedClip.drawnSdHead(): SdPrimariesHead? =
    if (drawsFrames) bounds.sdPrimariesOf(this)?.let(::SdPrimariesHead) else null

  private fun ResolvedClip.ownedAudioItem(mixesAudio: Boolean): EditedMediaItem {
    val preroll = bounds.audioPrerollOf(this)
    val opens = preroll?.opens ?: start
    return EditedMediaItem
      .Builder(clipped(preroll?.unit ?: start, end + (preroll?.encoderDelay ?: Duration.ZERO), always = true))
      .setRemoveVideo(true)
      .apply { sourceDuration(info) }
      .setFrameRate(plan.output.frameRate.wholeRateAtOrAbove)
      .setEffects(
        Effects(
          clipAudioSpeed(start - opens, steadyFactor, outputDuration, clipAudioProcessors(mixesAudio, liveGain)),
          emptyList(),
        ),
      ).build()
  }

  private fun ResolvedClip.copyEnd(removeVideo: Boolean): Duration =
    if (plan.path == ExportPath.Copy && !removeVideo && info.video != null && end < info.duration) {
      start + outputSlotTime(plan.videoSlots, plan.output.frameRate)
    } else {
      end
    }

  private fun ResolvedClip.atSpeed(
    decoded: Duration,
    length: Duration,
  ): ClipPace? =
    if (speed.constantFactor == 1.0) {
      null
    } else {
      ConstantClipSpeed(steadyFactor, decoded.inWholeMicroseconds, length.inWholeMicroseconds)
    }

  private fun EditedMediaItem.Builder.sourceDuration(info: MediaInfo) {
    if (info.duration > Duration.ZERO) setDurationUs(info.duration.inWholeMicroseconds)
  }

  private fun ResolvedClip.clipped(
    from: Duration,
    to: Duration,
    always: Boolean = false,
  ): MediaItem =
    MediaItem
      .Builder()
      .setUri(source.toAndroidUri())
      .setTag(ChosenTracks(audioTrack?.ordinal))
      .apply {
        if (always || from > Duration.ZERO || to < info.duration) {
          setClippingConfiguration(
            MediaItem.ClippingConfiguration
              .Builder()
              .setStartPositionUs(from.inWholeMicroseconds)
              .setEndPositionUs(to.inWholeMicroseconds)
              .setStartsAtKeyFrame(startsAtKeyFrame)
              .build(),
          )
        }
      }.build()

  private fun ResolvedClip.picture(): HeldPicture? =
    when (val source = source) {
      is MediaSource.Image -> {
        HeldPicture(source.image.toAndroidUri(stillFormat), stillFormat?.let { "$IMAGE_MIME_PREFIX$it" })
      }
      is MediaSource.Solid -> {
        HeldPicture(solidPngUri(source.color.argb, checkNotNull(info.video).displaySize), PNG_MIME)
      }
      is MediaSource.Path, is MediaSource.Uri, is MediaSource.Bytes -> {
        null
      }
    }

  private fun ResolvedClip.pictureItem(
    picture: HeldPicture,
    length: Duration,
    removeAudio: Boolean,
    removeVideo: Boolean,
    placed: PictureSlots? = null,
  ): EditedMediaItem {
    val rate = plan.output.frameRate

    val mediaItem =
      MediaItem
        .Builder()
        .setUri(picture.uri)
        .apply { picture.mimeType?.let { setMimeType(it) } }
        .setImageDurationMs(length.heldMilliseconds())
        .apply { plan.hdrTransfer?.takeIf { source is MediaSource.Solid }?.let { setTag(PictureGrade(it)) } }
        .build()

    return EditedMediaItem
      .Builder(mediaItem)
      .setRemoveAudio(removeAudio)
      .setRemoveVideo(removeVideo)
      .setDurationUs(length.inWholeMicroseconds)
      .setFrameRate(rate.wholeRateAtOrAbove)
      .setEffects(
        Effects(
          emptyList(),
          if (removeVideo) {
            emptyList()
          } else {
            listOfNotNull(placed?.let(wrapper::wrap)) +
              clipVideoEffects(
                plan.fill,
                plan.output.size,
                wrapper,
                transfer = plan.hdrTransfer,
                paint = (source as? MediaSource.Solid)?.let { SolidPaint(it.color, plan.hdrTransfer) },
              )
          },
        ),
      ).build()
  }
}

private fun Duration.heldMilliseconds(): Long =
  ((inWholeMicroseconds + MICROS_PER_MILLISECOND / 2) / MICROS_PER_MILLISECOND).coerceAtLeast(1)

private val ResolvedClip.stillFormat: String?
  get() =
    info.video
      ?.codec
      ?.name
      ?.lowercase()
      ?.takeIf { it.isNotBlank() }

internal const val GAP_MEDIA_ID = "filmstrip:gap"

internal val EditedMediaItem.isGap: Boolean
  get() = mediaItem.localConfiguration == null || mediaItem.mediaId == GAP_MEDIA_ID

private const val GAP_FRAME_URI =
  "data:image/png;base64," +
    "iVBORw0KGgoAAAANSUhEUgAAABAAAAAQCAYAAAAf8/9hAAAAEklEQVR42mNgGAWjYBSMAggAAAQQAAGvRYgsAAAAAElFTkSuQmCC"

private const val IMAGE_MIME_PREFIX = "image/"

private const val GAP_FRAME_MIME = "${IMAGE_MIME_PREFIX}png"

private const val PNG_MIME = GAP_FRAME_MIME

private class HeldPicture(
  val uri: Uri,
  val mimeType: String?,
)

private const val MICROS_PER_MILLISECOND = 1000L

internal val ResolvedClip.steadyFactor: Double
  get() = checkNotNull(speed.constantFactor) { "media3 lays one factor a clip." }
