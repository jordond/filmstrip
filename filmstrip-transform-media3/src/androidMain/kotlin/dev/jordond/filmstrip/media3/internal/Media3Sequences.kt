package dev.jordond.filmstrip.media3.internal

import android.net.Uri
import android.os.Build
import androidx.media3.common.C
import androidx.media3.common.Effect
import androidx.media3.common.MediaItem
import androidx.media3.common.SpeedParameters
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.EditedMediaItemSequence
import androidx.media3.transformer.Effects
import dev.jordond.filmstrip.color.ArgbColor
import dev.jordond.filmstrip.edit.TrackContent
import dev.jordond.filmstrip.edit.outputSlotOf
import dev.jordond.filmstrip.edit.outputSlotTime
import dev.jordond.filmstrip.edit.outputSlotsOf
import dev.jordond.filmstrip.export.ExportPath
import dev.jordond.filmstrip.geometry.Fill
import dev.jordond.filmstrip.geometry.NormalizedRect
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.media.describe
import dev.jordond.filmstrip.media3.internal.alpha.alphaJoinHead
import dev.jordond.filmstrip.media3.internal.bounds.AudioPreroll
import dev.jordond.filmstrip.media3.internal.bounds.ChosenTracks
import dev.jordond.filmstrip.media3.internal.bounds.Media3ClipReads
import dev.jordond.filmstrip.media3.internal.bounds.PictureGrade
import dev.jordond.filmstrip.media3.internal.fill.SolidPaint
import dev.jordond.filmstrip.media3.internal.route.LaneCompositorSettings
import dev.jordond.filmstrip.media3.internal.route.MEDIA3_TWO_LANE_MIN_SDK
import dev.jordond.filmstrip.media3.internal.route.Media3Route
import dev.jordond.filmstrip.media3.internal.route.layersSecond
import dev.jordond.filmstrip.media3.internal.route.primaryHeldTail
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedClip
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedComposition
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedTrack
import dev.jordond.filmstrip.transform.internal.videoSlots
import kotlin.time.Duration
import kotlin.time.Duration.Companion.microseconds
import kotlin.time.Duration.Companion.milliseconds

internal class Lowering(
  internal val plan: ResolvedComposition,
  internal val wrapper: EffectWrapper,
  internal val bounds: Media3ClipReads,
  private val ownsAudioSpeed: Boolean,
  private val exactLengths: Boolean,
  private val liveGain: Boolean,
  private val writesEverySlot: Boolean = false,
  private val slotPin: SlotPin? = null,
  private val drawsFrames: Boolean = false,
  private val route: Media3Route = Media3Route.Single,
  private val lanes: LaneCompositorSettings? = null,
  private val sdkInt: Int = Build.VERSION.SDK_INT,
) {
  internal fun tail(layer: Int?): List<Effect> = plan.itemVideoTail(route, layer).map(wrapper::wrap)

  val holdsSlots: Boolean =
    route == Media3Route.TwoInput &&
      sdkInt >= MEDIA3_TWO_LANE_MIN_SDK &&
      writesEverySlot &&
      exactLengths &&
      slotPin == null &&
      plan.path != ExportPath.Copy

  fun videoSequences(): List<EditedMediaItemSequence> {
    if (lanes == null) {
      return plan.tracks
        .filter { it.clips.isNotEmpty() && it.content != TrackContent.Audio }
        .mapNotNull { gridSequence(it) }
    }
    val rate = plan.output.frameRate
    val primary = plan.tracks.first()
    val held = plan.primaryHeldTail
    val end =
      maxOf(primary.clips.maxOf { outputSlotsOf(it.span, rate).last + 1 }, if (held.isEmpty()) 0L else held.last + 1)
    return lanes.roles.map { role ->
      val layer = plan.tracks[role.trackIndex]
      when {
        role.trackIndex == 0 -> {
          laneSequence(primary, role.lane, end, held, null)
        }
        plan.layersSecond(role.trackIndex) -> {
          val lastSlot =
            layer.clips.maxOf { clip ->
              outputSlotsOf(clip.span, rate).let { if (it.isEmpty()) -1L else it.last }
            }
          laneSequence(layer, role.lane, end, lastSlot + 1 until end, role.trackIndex)
        }
        else -> {
          checkNotNull(gridSequence(layer, end)) { "Layer track ${role.trackIndex} lays no sequence." }
        }
      }
    }
  }

  private fun gridSequence(
    track: ResolvedTrack,
    end: Long? = null,
  ): EditedMediaItemSequence? {
    val rate = plan.output.frameRate
    val layer = plan.tracks.indexOf(track).takeIf { track.layer != null }
    val builder = EditedMediaItemSequence.Builder(setOf(C.TRACK_TYPE_VIDEO))
    val leadSlots = outputSlotOf(track.start, rate)
    val lead = outputSlotTime(leadSlots, rate)
    if (lead > Duration.ZERO) {
      builder.addItem(gapItem(lead, rate, PictureSlots(0L, 0L, leadSlots.toInt(), rate), layer))
    }
    var at = if (lead > Duration.ZERO) lead.laidBy() else lead

    var laid = false
    val holding = track.clips.lastOrNull { !outputSlotsOf(it.span, rate).isEmpty() }
    track.clips.forEach { clip ->
      val slots = outputSlotsOf(clip.span, rate)
      if (slots.isEmpty()) return@forEach
      val tail = if (clip === holding && layer != null && end != null) slots.last + 1 until end else LongRange.EMPTY
      at = builder.lay(clip, slots, at, tail, layer = layer, endsSequence = clip === holding)
      laid = true
    }
    return if (laid) builder.build() else null
  }

  private fun laneSequence(
    track: ResolvedTrack,
    lane: Int,
    end: Long,
    held: LongRange,
    layer: Int?,
  ): EditedMediaItemSequence {
    val rate = plan.output.frameRate
    val builder = EditedMediaItemSequence.Builder(setOf(C.TRACK_TYPE_VIDEO))
    val holding = track.clips.last()
    var next = 0L
    var at = Duration.ZERO

    fun gapUntil(slot: Long) {
      if (slot <= next) return
      val length = outputSlotTime(slot, rate) - outputSlotTime(next, rate)
      builder.addItem(
        gapItem(
          length,
          rate,
          PictureSlots(at.inWholeMicroseconds, next, (slot - next).toInt(), rate),
          layer,
          endsSequence = slot >= end,
        ),
      )
      at += length.laidBy()
      next = slot
    }

    track.clips.filter { it.lane == lane && track.content != TrackContent.Audio }.forEach { clip ->
      val slots = outputSlotsOf(clip.span, rate)
      if (slots.isEmpty()) return@forEach
      gapUntil(slots.first)
      val tail = if (clip === holding) held else LongRange.EMPTY
      val laidTo = if (tail.isEmpty()) slots.last + 1 else tail.last + 1
      at = builder.lay(clip, slots, at, tail, layer, endsSequence = laidTo >= end)
      next = laidTo
    }
    gapUntil(end)
    return builder.build()
  }

  private fun EditedMediaItemSequence.Builder.lay(
    clip: ResolvedClip,
    slots: LongRange,
    at: Duration,
    held: LongRange = LongRange.EMPTY,
    layer: Int? = null,
    endsSequence: Boolean = false,
  ): Duration {
    val rate = plan.output.frameRate
    val laidTo = if (held.isEmpty()) slots.last + 1 else held.last + 1
    val length = outputSlotTime(laidTo, rate) - outputSlotTime(slots.first, rate)
    val picture = clip.picture()
    val placed = PictureSlots(at.inWholeMicroseconds, slots.first, (laidTo - slots.first).toInt(), rate)
    return when {
      picture != null -> {
        addItem(
          clip.pictureItem(picture, length, removeAudio = true, removeVideo = false, placed, layer, endsSequence),
        )
        at + length.laidBy()
      }
      clip.info.video == null -> {
        addItem(gapItem(length, rate, placed, layer, endsSequence))
        at + length.laidBy()
      }
      else -> {
        val shown =
          bounds[clip]
            ?.let { ShownFrames.of(clip, it, rate, held, if (holdsSlots) LANE_SKIP_AFTER_US else 1L) }
            ?.leading(if (holdsSlots) LANE_LEAD_US else 0L)
        val holdsFrom =
          shown?.let {
            outputSlotOf(outputSlotTime(slots.first, rate) + it.lastShownUs.microseconds, rate) +
              1
          }
        if (holdsSlots && endsSequence && shown != null && holdsFrom != null && holdsFrom < laidTo) {
          val own = outputSlotTime(holdsFrom, rate) - outputSlotTime(slots.first, rate)
          val holder = HeldFrame()
          addItem(clip.gridItem(shown.endingAt(own.inWholeMicroseconds), own, rate, at, layer, holder))
          val heldLength = length - own
          addItem(heldTailItem(clip, heldLength, rate, at + own, layer, holder))
          at + own + heldLength
        } else if (shown == null && !held.isEmpty()) {
          val own = outputSlotTime(slots.last + 1, rate) - outputSlotTime(slots.first, rate)
          addItem(clip.gridItem(null, own, rate, at, layer))
          val heldLength = length - own
          val gapAt = at + own
          addItem(
            gapItem(
              heldLength,
              rate,
              PictureSlots(gapAt.inWholeMicroseconds, held.first, (held.last + 1 - held.first).toInt(), rate),
              layer,
              endsSequence,
            ),
          )
          gapAt + heldLength.laidBy()
        } else {
          addItem(clip.gridItem(shown, length, rate, at, layer))
          at + length
        }
      }
    }
  }

  private fun Duration.laidBy(): Duration = if (exactLengths) this else heldMilliseconds().milliseconds

  fun exactSequences(
    track: ResolvedTrack,
    trackTypes: Set<Int>,
  ): List<EditedMediaItemSequence> {
    if (trackTypes.isEmpty()) return emptyList()
    val removeAudio = C.TRACK_TYPE_AUDIO !in trackTypes
    val removeVideo = C.TRACK_TYPE_VIDEO !in trackTypes
    val mixesAudio = track.clips.size > 1
    return track.clips
      .groupBy { it.lane }
      .toSortedMap()
      .values
      .map { laid ->
        val builder = EditedMediaItemSequence.Builder(trackTypes)
        var laidTo = Duration.ZERO
        laid.forEach { clip ->
          val gapUs = clip.span.start.inWholeMicroseconds - laidTo.inWholeMicroseconds
          if (gapUs > 0L) builder.addGap(gapUs)
          laidTo = clip.span.start + clip.outputDuration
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
        builder.build()
      }
  }

  internal fun fillUnder(layer: Int?): Fill = if (layer != null) LAYER_SURROUND else plan.fill

  private fun ResolvedClip.gridItem(
    shown: ShownFrames?,
    length: Duration,
    rate: FrameRate,
    startsAt: Duration,
    layer: Int?,
    handsOn: HeldFrame? = null,
  ): EditedMediaItem {
    val played = speed.sourceOffsetAt(length)
    val opens = shown?.opens ?: start
    val closes = shown?.closes ?: if (end - start > played) start + played else end
    val pace = if (shown != null) SlotPace(shown, speed) else atSpeed(closes - opens, length)

    return clippedItem(opens, closes, always = true)
      .setRemoveAudio(true)
      .apply {
        pace?.let { setSpeed(SpeedParameters(it, true)) }
      }.setFrameRate(rate.wholeRateAtOrAbove)
      .setEffects(
        Effects(
          emptyList(),
          listOfNotNull(
            alphaJoinHead(
              CompositionClock(startsAt, speed, (pace as? SlotPace)?.shown.orEmpty()),
              opens,
            )?.let(wrapper::wrap),
            shown
              ?.takeIf { holdsSlots && (it.repeatsUs.isNotEmpty() || handsOn != null) }
              ?.let {
                wrapper.wrap(
                  SlotHold(
                    startsAt.inWholeMicroseconds,
                    it.shown.map { (written, _) -> written },
                    slotRepeatToleranceUs(rate),
                    handsOn ?: HeldFrame(),
                    handsOn != null,
                  ),
                )
              },
            shown
              ?.takeIf {
                !holdsSlots && writesEverySlot && it.repeatsUs.isNotEmpty()
              }?.let {
                wrapper.wrap(
                  SlotRepeat(it.repeatsUs, startsAt.inWholeMicroseconds, slotRepeatToleranceUs(rate), slotPin),
                )
              },
          ) +
            clipVideoEffects(
              fillUnder(layer),
              plan.output.size,
              wrapper,
              bounds.sdPrimariesOf(this),
              plan.hdrTransfer,
            ) +
            tail(layer),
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
    return clippedItem(start, copyEnd(removeVideo), always = speed.constantFactor != 1.0)
      .setRemoveAudio(removeAudio)
      .setRemoveVideo(removeVideo)
      .apply {
        setFrameRate(plan.output.frameRate.wholeRateAtOrAbove)
        atSpeed(sourceDuration, outputDuration)?.let { setSpeed(SpeedParameters(it, true)) }
      }.setEffects(
        Effects(
          if (removeAudio) {
            emptyList()
          } else {
            listOfNotNull(
              AudioLengthPin(outputDuration, reportsLength = false, pads = exactLengths)
                .takeIf { speed.constantFactor != 1.0 },
            ) +
              clipAudioProcessors(mixesAudio, liveGain)
          },
          if (removeVideo) {
            emptyList()
          } else {
            listOfNotNull(drawnSdHead()) + effects.toMedia3Effects().map(wrapper::wrap) + tail(null)
          },
        ),
      ).build()
  }

  private fun ResolvedClip.drawnSdHead(): SdPrimariesHead? =
    if (drawsFrames) bounds.sdPrimariesOf(this)?.let(::SdPrimariesHead) else null

  private fun ResolvedClip.ownedAudioItem(mixesAudio: Boolean): EditedMediaItem {
    val preroll = bounds.audioPrerollOf(this)
    val opens = preroll?.opens ?: start
    return clippedItem(preroll?.unit ?: start, end + (preroll?.encoderDelay ?: Duration.ZERO), always = true)
      .setRemoveVideo(true)
      .setFrameRate(plan.output.frameRate.wholeRateAtOrAbove)
      .setEffects(
        Effects(
          clipAudioSpeed(start - opens, speed, outputDuration, clipAudioProcessors(mixesAudio, liveGain)),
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
      StepPace(speed, decoded.inWholeMicroseconds, length.inWholeMicroseconds)
    }

  private fun ResolvedClip.clippedItem(
    from: Duration,
    to: Duration,
    always: Boolean,
  ): EditedMediaItem.Builder {
    val clips = always || from > Duration.ZERO || to < info.duration
    val mediaItem =
      MediaItem
        .Builder()
        .setUri(source.toAndroidUri())
        .setTag(ChosenTracks(audioTrack?.ordinal))
        .apply {
          if (clips) {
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
    val media3ItemDuration = if (clips) maxOf(info.duration, to) else info.duration
    return EditedMediaItem.Builder(mediaItem).apply {
      if (info.duration > Duration.ZERO) setDurationUs(media3ItemDuration.inWholeMicroseconds)
    }
  }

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
    layer: Int? = null,
    endsSequence: Boolean = false,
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
      .setFrameRate(imageRate(rate, endsSequence))
      .setEffects(
        Effects(
          emptyList(),
          if (removeVideo) {
            emptyList()
          } else {
            listOfNotNull(placedUnlessHeld(placed)) +
              clipVideoEffects(
                fillUnder(layer),
                plan.output.size,
                wrapper,
                transfer = plan.hdrTransfer,
                paint = (source as? MediaSource.Solid)?.let { SolidPaint(it.color, plan.hdrTransfer) },
              ) + tail(layer)
          },
        ),
      ).build()
  }
}

private val ResolvedClip.stillFormat: String?
  get() =
    info.video
      ?.codec
      ?.name
      ?.lowercase()
      ?.takeIf { it.isNotBlank() }

private const val PNG_MIME = GAP_FRAME_MIME

private class HeldPicture(
  val uri: Uri,
  val mimeType: String?,
)

private val LAYER_SURROUND: Fill = Fill.Solid(ArgbColor.Transparent)
