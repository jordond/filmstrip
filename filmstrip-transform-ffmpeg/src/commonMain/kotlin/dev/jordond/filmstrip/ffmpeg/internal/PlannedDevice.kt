package dev.jordond.filmstrip.ffmpeg.internal

import dev.jordond.filmstrip.FilmstripError
import dev.jordond.filmstrip.capability.DeviceCapabilities
import dev.jordond.filmstrip.ffmpeg.internal.lowering.FfmpegEncoder
import dev.jordond.filmstrip.ffmpeg.internal.lowering.ffmpegEncoderNamed
import dev.jordond.filmstrip.ffmpeg.internal.process.ProbeAnswer
import dev.jordond.filmstrip.ffmpeg.internal.process.Toolchain
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.transform.internal.EncoderAsk
import dev.jordond.filmstrip.transform.internal.HDR_PROBE_SIZE
import dev.jordond.filmstrip.transform.internal.RESOLUTION_LADDER
import dev.jordond.filmstrip.transform.internal.geometry.MeasuredFrame
import dev.jordond.filmstrip.transform.internal.negotiation.fittedBetween

internal sealed interface PlannedDevice {
  class Settled(
    val device: DeviceCapabilities,
  ) : PlannedDevice

  class Refused(
    val error: FilmstripError,
  ) : PlannedDevice
}

internal fun Toolchain.unmeasuredDevice(): DeviceCapabilities = EncoderReading(this).device()

internal class EncoderReading(
  private val toolchain: Toolchain,
) {
  private val reads = mutableMapOf<String, EncoderRead>()
  private var supportsHdr: Boolean? = null

  var revision: Int = 0
    private set

  fun device(): DeviceCapabilities = deviceOf(asked = false)

  suspend fun settle(
    runtime: FfmpegRuntime,
    readsHdrForRefusal: Boolean = true,
    askOf: (DeviceCapabilities) -> EncoderAsk?,
  ): PlannedDevice {
    while (true) {
      val asking = deviceOf(asked = true)
      val ask = askOf(asking)
      val step =
        when {
          ask != null -> runtime.stepFor(ask)
          readsHdrForRefusal && supportsHdr == null && asking.supportsHdrEncoding -> runtime.hdrStep(asking)
          else -> Step.Settled
        }
      when (step) {
        is Step.Refused -> return PlannedDevice.Refused(step.error)
        Step.Read -> revision++
        Step.Settled -> return PlannedDevice.Settled(device())
      }
    }
  }

  private suspend fun FfmpegRuntime.stepFor(ask: EncoderAsk): Step {
    val encoder = ask.encoderName?.let(::ffmpegEncoderNamed) ?: return Step.Settled
    val read = readFor(encoder, ask.frame)
    if (read != Step.Settled) return read
    if (!ask.encodesHdr || supportsHdr != null) return Step.Settled
    return hdrOf(encoder)
  }

  private suspend fun FfmpegRuntime.hdrStep(asking: DeviceCapabilities): Step {
    val encoder = checkNotNull(asking.video.hdrEncoder()) { NO_HDR_ENCODER }
    val read = readFor(encoder, HDR_PROBE_SIZE)
    return if (read != Step.Settled) read else hdrOf(encoder)
  }

  private suspend fun FfmpegRuntime.hdrOf(encoder: FfmpegEncoder): Step =
    when (val hdr = encodesHdr(toolchain, encoder)) {
      is ProbeAnswer.Expired -> Step.Refused(hdr.timedOut())
      is ProbeAnswer.Answered -> Step.Read.also { supportsHdr = hdr.value }
    }

  private suspend fun FfmpegRuntime.readFor(
    encoder: FfmpegEncoder,
    frame: Size,
  ): Step {
    val floor =
      when (val read = reads[encoder.name]) {
        null -> {
          return when (val answer = floorOf(toolchain, encoder)) {
            is ProbeAnswer.Expired -> Step.Refused(answer.timedOut())
            is ProbeAnswer.Answered -> Step.Read.also { reads[encoder.name] = answer.value.floorRead() }
          }
        }
        EncoderRead.Absent -> {
          return Step.Settled
        }
        is EncoderRead.Floor -> {
          read.floor
        }
        is EncoderRead.Read -> {
          if (read.exact ||
            frame.liftedTo(read.floor).fits(read.ceiling)
          ) {
            return Step.Settled
          } else {
            read.floor
          }
        }
      }
    return when (val answer = ceilingHolding(toolchain, encoder, frame.liftedTo(floor))) {
      is ProbeAnswer.Expired -> {
        Step.Refused(answer.timedOut())
      }
      is ProbeAnswer.Answered -> {
        reads[encoder.name] = answer.value?.let { (ceiling, exact) -> EncoderRead.Read(floor, ceiling, exact) }
          ?: EncoderRead.Absent
        Step.Read
      }
    }
  }

  private fun deviceOf(asked: Boolean): DeviceCapabilities {
    val video =
      toolchain.videoEncoders().mapNotNull { (codec, encoder) ->
        when (val read = reads[encoder.name]) {
          null -> {
            capabilityOf(codec, encoder, ANY_FLOOR, ANY_CEILING)
          }
          EncoderRead.Absent -> {
            null
          }
          is EncoderRead.Floor -> {
            capabilityOf(codec, encoder, read.floor, ANY_CEILING)
          }
          is EncoderRead.Read -> {
            capabilityOf(codec, encoder, read.floor, if (asked && !read.exact) ANY_CEILING else read.ceiling)
          }
        }
      }
    return DeviceCapabilities(
      video = video,
      audio = toolchain.audioEncoders(),
      supportsHdrEncoding = supportsHdr ?: (video.hdrEncoder()?.hdrPixelFormat != null),
      concurrentSessionBudget = null,
    )
  }

  private fun Size.liftedTo(floor: Size): Size =
    checkNotNull(MeasuredFrame(this).fittedBetween(floor, null, ENCODER_SIZE_ALIGNMENT))

  private fun Size.fits(ceiling: Size): Boolean = width <= ceiling.width && height <= ceiling.height

  private fun Size?.floorRead(): EncoderRead = this?.let(EncoderRead::Floor) ?: EncoderRead.Absent

  private sealed interface Step {
    object Read : Step

    object Settled : Step

    class Refused(
      val error: FilmstripError,
    ) : Step
  }

  private sealed interface EncoderRead {
    object Absent : EncoderRead

    class Floor(
      val floor: Size,
    ) : EncoderRead

    class Read(
      val floor: Size,
      val ceiling: Size,
      val exact: Boolean,
    ) : EncoderRead
  }
}

private suspend fun FfmpegRuntime.ceilingHolding(
  toolchain: Toolchain,
  encoder: FfmpegEncoder,
  frame: Size,
): ProbeAnswer<Pair<Size, Boolean>?> {
  val holding = RESOLUTION_LADDER.lastOrNull { it.width >= frame.width && it.height >= frame.height }
  if (holding != null) {
    when (val rung = canEncode(toolchain, encoder, holding)) {
      is ProbeAnswer.Expired -> {
        return rung
      }
      is ProbeAnswer.Answered -> {
        if (rung.value) {
          return ProbeAnswer.Answered(holding to (holding == RESOLUTION_LADDER.first()))
        }
      }
    }
  }
  return when (val ceiling = ceilingOf(toolchain, encoder)) {
    is ProbeAnswer.Expired -> ceiling
    is ProbeAnswer.Answered -> ProbeAnswer.Answered(ceiling.value?.let { it to true })
  }
}

private const val NO_HDR_ENCODER = "A device that reads as encoding HDR names the encoder that would."

private val ANY_FLOOR = Size(1, 1)
private val ANY_CEILING = Size(Int.MAX_VALUE, Int.MAX_VALUE)
