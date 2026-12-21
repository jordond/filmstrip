@file:OptIn(ExperimentalWasmJsInterop::class)

package dev.jordond.filmstrip.webcodecs.internal

import dev.jordond.filmstrip.transform.internal.copy.COPY_PACKET_MARGIN
import dev.jordond.filmstrip.transform.internal.copy.CopyPacket
import dev.jordond.filmstrip.transform.internal.copy.CopyPacketRead
import dev.jordond.filmstrip.transform.internal.copy.CopyPacketWindow
import dev.jordond.filmstrip.transform.internal.copy.MAX_COPY_PACKET_RATE
import dev.jordond.filmstrip.transform.internal.copy.copyPacketCap
import dev.jordond.filmstrip.webcodecs.internal.interop.BufferTarget
import dev.jordond.filmstrip.webcodecs.internal.interop.EncodedAudioPacketSource
import dev.jordond.filmstrip.webcodecs.internal.interop.EncodedPacket
import dev.jordond.filmstrip.webcodecs.internal.interop.EncodedPacketSink
import dev.jordond.filmstrip.webcodecs.internal.interop.EncodedVideoPacketSource
import dev.jordond.filmstrip.webcodecs.internal.interop.InputAudioTrack
import dev.jordond.filmstrip.webcodecs.internal.interop.InputVideoTrack
import dev.jordond.filmstrip.webcodecs.internal.interop.JsOptions
import dev.jordond.filmstrip.webcodecs.internal.interop.Output
import dev.jordond.filmstrip.webcodecs.internal.interop.asString
import dev.jordond.filmstrip.webcodecs.internal.interop.await
import dev.jordond.filmstrip.webcodecs.internal.interop.mimeTypeOf
import dev.jordond.filmstrip.webcodecs.internal.interop.outputFormatOf
import kotlin.js.ExperimentalWasmJsInterop
import kotlin.js.JsAny
import kotlin.time.Duration.Companion.seconds
import kotlin.time.DurationUnit

internal class BrowserStreamCopy(
  private val render: BrowserRender,
  private val sources: SourceCache,
) {
  suspend fun run(onProgress: suspend (Long, Double) -> Unit): PipelineResult {
    val clip = render.clips.first()
    val reader = sources.open(clip.source) ?: throw BrowserExportFailure(unreadableMessage(clip.source))
    val videoTrack = reader.videoTrack() ?: throw BrowserExportFailure(unreadableMessage(clip.source))
    val audioTrack = reader.audioTrack(clip.audioTrack)

    val target = BufferTarget()
    val output =
      Output(
        JsOptions()
          .put("format", outputFormatOf(render.container))
          .put("target", target)
          .build(),
      )
    var finished = false
    try {
      val videoSource = EncodedVideoPacketSource(videoTrack.codecString())
      val rotation = videoTrack.getRotation().await().toInt()
      val trackOptions = JsOptions()
      if (rotation != 0) trackOptions.put("rotation", rotation)
      output.addVideoTrack(videoSource, trackOptions.build())
      val audioSource =
        audioTrack?.let { track ->
          val source = EncodedAudioPacketSource(track.codecString())
          output.addAudioTrack(source, JsOptions().build())
          source
        }

      output.start().await()

      val videoSink = EncodedPacketSink(videoTrack)
      val audioSink = audioTrack?.let { EncodedPacketSink(it) }
      val start = clip.trimStartUs / MICROS_PER_SECOND
      val end = clip.trimEndUs / MICROS_PER_SECOND
      val videoStart = videoSink.openAt(start)
      val audioStart = audioSink?.openAt(start)
      val origin = listOfNotNull(videoStart?.timestamp, audioStart?.timestamp).minOrNull() ?: 0.0

      val keptVideo = render.copyVideoPackets
      val copied =
        copyPackets(
          sink = videoSink,
          from = videoStart,
          origin = origin,
          decoderConfig = videoTrack.getDecoderConfig().await(),
          keeps = { count, _ -> keptVideo == null || count < keptVideo },
          add = { packet, meta -> videoSource.addPacket(packet, meta) },
          onPacket = onProgress,
        )
      if (audioTrack != null && audioSource != null && audioSink != null) {
        copyPackets(
          sink = audioSink,
          from = audioStart,
          origin = origin,
          decoderConfig = audioTrack.getDecoderConfig().await(),
          keeps = { _, packet -> packet.timestamp < end },
          add = { packet, meta -> audioSource.addPacket(packet, meta) },
          onPacket = { _, _ -> },
        )
      }

      output.finalize().await()
      val buffer = target.buffer ?: throw BrowserExportFailure(NO_BUFFER)
      finished = true
      return PipelineResult(EncodedFile(buffer, mimeTypeOf(render.container, hasVideo = true)), copied)
    } finally {
      if (!finished) runCatching { output.cancel() }
    }
  }

  private suspend fun copyPackets(
    sink: EncodedPacketSink,
    from: EncodedPacket?,
    origin: Double,
    decoderConfig: JsAny?,
    keeps: (Long, EncodedPacket) -> Boolean,
    add: suspend (EncodedPacket, JsAny?) -> Unit,
    onPacket: suspend (Long, Double) -> Unit,
  ): Long {
    var meta = decoderConfig?.let { JsOptions().put("decoderConfig", it).build() }
    var count = 0L
    val stream = PacketStream(if (from == null) sink.packets() else sink.packets(from)) {}

    try {
      while (true) {
        val packet = stream.next() ?: break
        if (!keeps(count, packet)) break
        add(packet.rebasedOnto(origin), meta)
        meta = null
        count++
        onPacket(count, (packet.timestamp - origin) * MICROS_PER_SECOND)
      }
    } finally {
      stream.close()
    }
    return count
  }

  private companion object {
    const val NO_BUFFER = "The muxer finalized without producing a buffer."
  }
}

private const val KEY_PACKET_TYPE = "key"

private val EncodedPacket.isKeyPacket: Boolean
  get() = type.asString() == KEY_PACKET_TYPE

internal suspend fun SourceCache.copyPacketsOf(window: CopyPacketWindow): CopyPacketRead {
  val track = open(window.source)?.videoTrack() ?: return CopyPacketRead.Failed(unreadableMessage(window.source))
  val sink = EncodedPacketSink(track)
  return try {
    val from = sink.openAt(window.from.toDouble(DurationUnit.SECONDS))
    CopyPacketRead.Read(
      sink.copyPacketsFrom(from, window.to.toDouble(DurationUnit.SECONDS), copyPacketCap(window.from, window.to)),
    )
  } catch (failure: BrowserExportFailure) {
    CopyPacketRead.Failed(failure.message ?: unreadableMessage(window.source))
  }
}

internal suspend fun EncodedPacketSink.copyPacketsFrom(
  from: EncodedPacket?,
  endSeconds: Double,
  cap: Int,
): List<CopyPacket> {
  val metadataOnly = JsOptions().put("metadataOnly", true).build()
  val closes = endSeconds + COPY_PACKET_MARGIN.toDouble(DurationUnit.SECONDS)
  return buildList {
    var packet = from ?: getFirstPacket(metadataOnly).await()
    while (packet != null) {
      if (size >= cap) throw BrowserExportFailure(pastCopyCap(cap, closes))
      add(CopyPacket(packet.timestamp.seconds, packet.isKeyPacket))
      if (packet.timestamp >= closes) break
      packet = getNextPacket(packet, metadataOnly).await()
    }
  }
}

private fun pastCopyCap(
  cap: Int,
  closes: Double,
): String =
  "A copy lists more than $cap video packets up to $closes s, past the $MAX_COPY_PACKET_RATE fps a copy reads its " +
    "packets at."

private suspend fun EncodedPacketSink.openAt(seconds: Double): EncodedPacket? = getKeyPacket(seconds).await()

private fun EncodedPacket.rebasedOnto(origin: Double): EncodedPacket =
  if (origin == 0.0) this else clone(JsOptions().put("timestamp", timestamp - origin).build())

private suspend fun InputVideoTrack.codecString(): String =
  getCodec().await()?.asString()
    ?: throw BrowserExportFailure("mediabunny read a video track with no codec name.")

private suspend fun InputAudioTrack.codecString(): String =
  getCodec().await()?.asString()
    ?: throw BrowserExportFailure("mediabunny read an audio track with no codec name.")

private suspend fun EncodedVideoPacketSource.addPacket(
  packet: EncodedPacket,
  meta: JsAny?,
) {
  if (meta != null) add(packet, meta).await() else add(packet).await()
}

private suspend fun EncodedAudioPacketSource.addPacket(
  packet: EncodedPacket,
  meta: JsAny?,
) {
  if (meta != null) add(packet, meta).await() else add(packet).await()
}

internal typealias PacketStream = PulledStream<EncodedPacket>
