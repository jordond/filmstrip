package dev.jordond.filmstrip.ffmpeg.internal

import dev.jordond.filmstrip.CapabilitiesResult
import dev.jordond.filmstrip.FilmstripError
import dev.jordond.filmstrip.capability.DeviceCapabilities
import dev.jordond.filmstrip.ffmpeg.FfmpegBinaries
import dev.jordond.filmstrip.ffmpeg.FfmpegConfig
import dev.jordond.filmstrip.ffmpeg.internal.FfmpegRuntime.Companion.of
import dev.jordond.filmstrip.ffmpeg.internal.lowering.ConcatEntry
import dev.jordond.filmstrip.ffmpeg.internal.lowering.DecodedFrame
import dev.jordond.filmstrip.ffmpeg.internal.lowering.SdColor
import dev.jordond.filmstrip.ffmpeg.internal.lowering.concatListText
import dev.jordond.filmstrip.ffmpeg.internal.lowering.listablePath
import dev.jordond.filmstrip.ffmpeg.internal.probe.FirstFrame
import dev.jordond.filmstrip.ffmpeg.internal.probe.KeyWindows
import dev.jordond.filmstrip.ffmpeg.internal.probe.LayerRead
import dev.jordond.filmstrip.ffmpeg.internal.probe.PASS_PACKET_READ
import dev.jordond.filmstrip.ffmpeg.internal.probe.PASS_PROBE_MARGIN
import dev.jordond.filmstrip.ffmpeg.internal.probe.PROBE_ARGUMENTS
import dev.jordond.filmstrip.ffmpeg.internal.probe.PassListing
import dev.jordond.filmstrip.ffmpeg.internal.probe.PassPacket
import dev.jordond.filmstrip.ffmpeg.internal.probe.PassRead
import dev.jordond.filmstrip.ffmpeg.internal.probe.PassStream
import dev.jordond.filmstrip.ffmpeg.internal.probe.ProvenEntry
import dev.jordond.filmstrip.ffmpeg.internal.probe.SYNC_SAMPLE_WINDOW
import dev.jordond.filmstrip.ffmpeg.internal.probe.SourceStart
import dev.jordond.filmstrip.ffmpeg.internal.probe.UNLISTED_PACKETS
import dev.jordond.filmstrip.ffmpeg.internal.probe.copyPacketArguments
import dev.jordond.filmstrip.ffmpeg.internal.probe.firstFrameArguments
import dev.jordond.filmstrip.ffmpeg.internal.probe.keepingAlpha
import dev.jordond.filmstrip.ffmpeg.internal.probe.layeredFirstFrameArguments
import dev.jordond.filmstrip.ffmpeg.internal.probe.movieLengthAt
import dev.jordond.filmstrip.ffmpeg.internal.probe.packetCapReason
import dev.jordond.filmstrip.ffmpeg.internal.probe.parseCopyPacket
import dev.jordond.filmstrip.ffmpeg.internal.probe.parseDecodedFrame
import dev.jordond.filmstrip.ffmpeg.internal.probe.parseFirstFrame
import dev.jordond.filmstrip.ffmpeg.internal.probe.parseKeyPackets
import dev.jordond.filmstrip.ffmpeg.internal.probe.parseLayerRead
import dev.jordond.filmstrip.ffmpeg.internal.probe.parseLayeredFirstFrame
import dev.jordond.filmstrip.ffmpeg.internal.probe.parseMediaInfo
import dev.jordond.filmstrip.ffmpeg.internal.probe.parsePassPacket
import dev.jordond.filmstrip.ffmpeg.internal.probe.parseSdColor
import dev.jordond.filmstrip.ffmpeg.internal.probe.parseSourceStart
import dev.jordond.filmstrip.ffmpeg.internal.probe.parseSyncSample
import dev.jordond.filmstrip.ffmpeg.internal.probe.passPacketCap
import dev.jordond.filmstrip.ffmpeg.internal.probe.passProbeArguments
import dev.jordond.filmstrip.ffmpeg.internal.probe.provenEntry
import dev.jordond.filmstrip.ffmpeg.internal.probe.syncNeighboursArguments
import dev.jordond.filmstrip.ffmpeg.internal.probe.syncSampleArguments
import dev.jordond.filmstrip.ffmpeg.internal.probe.withLibvpxAlpha
import dev.jordond.filmstrip.ffmpeg.internal.process.BytesRoot
import dev.jordond.filmstrip.ffmpeg.internal.process.DEFAULT_BYTES_ROOT
import dev.jordond.filmstrip.ffmpeg.internal.process.FileStamp
import dev.jordond.filmstrip.ffmpeg.internal.process.FrameStream
import dev.jordond.filmstrip.ffmpeg.internal.process.LiveBinding
import dev.jordond.filmstrip.ffmpeg.internal.process.LiveFeedRequest
import dev.jordond.filmstrip.ffmpeg.internal.process.MotionChannels
import dev.jordond.filmstrip.ffmpeg.internal.process.ProbeAnswer
import dev.jordond.filmstrip.ffmpeg.internal.process.ProcessOutput
import dev.jordond.filmstrip.ffmpeg.internal.process.ProcessRunner
import dev.jordond.filmstrip.ffmpeg.internal.process.ProcessSecret
import dev.jordond.filmstrip.ffmpeg.internal.process.Scratch
import dev.jordond.filmstrip.ffmpeg.internal.process.TIMED_OUT
import dev.jordond.filmstrip.ffmpeg.internal.process.Toolchain
import dev.jordond.filmstrip.ffmpeg.internal.process.ToolchainLocator
import dev.jordond.filmstrip.ffmpeg.internal.process.ToolchainResult
import dev.jordond.filmstrip.ffmpeg.internal.process.bindLiveFeeds
import dev.jordond.filmstrip.ffmpeg.internal.process.bindMotionChannels
import dev.jordond.filmstrip.ffmpeg.internal.process.exclusively
import dev.jordond.filmstrip.ffmpeg.internal.process.fileStampOf
import dev.jordond.filmstrip.ffmpeg.internal.process.probeDeadline
import dev.jordond.filmstrip.ffmpeg.internal.process.probeExpiredReason
import dev.jordond.filmstrip.media.CodecKind
import dev.jordond.filmstrip.media.MediaInfo
import dev.jordond.filmstrip.transform.internal.KeyAsk
import dev.jordond.filmstrip.transform.internal.ProbeOperation
import dev.jordond.filmstrip.transform.internal.SyncNeighbours
import dev.jordond.filmstrip.transform.internal.copy.CopyPacket
import dev.jordond.filmstrip.transform.internal.copy.CopyPacketRead
import dev.jordond.filmstrip.transform.internal.copy.copyPacketCap
import dev.jordond.filmstrip.transform.internal.copy.copyPacketSpan
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.io.IOException
import kotlin.time.Duration

internal class FfmpegRuntime private constructor(
  val config: FfmpegConfig,
  val bytesRoot: BytesRoot = DEFAULT_BYTES_ROOT,
  val bindFeeds: (List<LiveFeedRequest>) -> LiveBinding = ::bindLiveFeeds,
  val deadline: (window: Duration) -> Duration = ::probeDeadline,
  private val runner: ProcessRunner = ProcessRunner(),
  val binaries: FfmpegBinaries? = null,
  val bindMotion: (Toolchain, Int) -> MotionChannels? = ::bindMotionChannels,
) {
  private val locator = ToolchainLocator(config, runner, deadline(Duration.ZERO), binaries)
  private val probeLock = Mutex()
  private val probes = mutableMapOf<String, Stamped<MediaInfo>>()

  private val colorReads = mutableMapOf<String, Stamped<ColorRead>>()
  private val sourceStarts = mutableMapOf<String, Stamped<SourceStart>>()
  private val layerReads = mutableMapOf<String, Stamped<LayerRead>>()
  private val syncSampleLock = Mutex()
  private val syncSamples = mutableMapOf<Triple<String, FileStamp?, Duration>, Duration?>()
  private val neighbourLock = Mutex()
  private val neighbourReads = LinkedHashMap<String, Stamped<KeyWindows>>()
  private val firstFrameLock = Mutex()
  private val firstFrames = mutableMapOf<String, Stamped<FirstFrame>>()
  private val passLock = Mutex()
  private val passReads = LinkedHashMap<PassKey, PassRead>()
  private val copyPacketLock = Mutex()
  private val copyPacketReads = mutableMapOf<String, PacketWindow>()
  private val capabilityLock = Mutex()
  private var capabilities: DeviceCapabilities? = null
  private val testEncodeLock = Mutex()
  private val testEncodes = mutableMapOf<List<String>, Boolean>()
  private val ceilingLock = Mutex()

  var probeSpawns: Int = 0
    private set

  var sdColorSpawns: Int = 0
    private set

  var firstFrameSpawns: Int = 0
    private set

  var syncSampleSpawns: Int = 0
    private set

  var syncNeighbourSpawns: Int = 0
    private set

  var passProbeSpawns: Int = 0
    private set

  var copyPacketSpawns: Int = 0
    private set

  var capabilityMeasures: Int = 0
    private set

  var streamSpawns: Int = 0
    private set

  suspend fun toolchain(): ToolchainResult = locator.toolchain()

  suspend fun capabilities(measure: suspend () -> CapabilitiesResult): CapabilitiesResult =
    capabilityLock.withLock {
      capabilities?.let { return@withLock CapabilitiesResult.Success(it) }
      capabilityMeasures++
      measure().also { if (it is CapabilitiesResult.Success) capabilities = it.capabilities }
    }

  suspend fun <T> oneCeilingAtATime(probe: suspend () -> T): T = ceilingLock.withLock { probe() }

  suspend fun testEncode(
    command: List<String>,
    expired: (Duration) -> ProbeAnswer.Expired,
  ): ProbeAnswer<Boolean> {
    testEncodeLock.withLock { testEncodes[command] }?.let { return ProbeAnswer.Answered(it) }
    val timeout = deadline(Duration.ZERO)
    val output = capture(command, timeout)
    if (output.timedOut) return expired(timeout)
    val encodes = output.started && output.exitCode == 0
    testEncodeLock.withLock { testEncodes[command] = encodes }
    return ProbeAnswer.Answered(encodes)
  }

  suspend fun capture(
    command: List<String>,
    timeout: Duration,
  ): ProcessOutput = runner.capture(command, timeout)

  suspend fun stream(
    command: List<String>,
    onStdout: (String) -> Unit,
    onStderr: (String) -> Unit,
    secret: ProcessSecret? = null,
  ): Int {
    streamSpawns++
    return runner.run(command, Duration.INFINITE, onStdout, onStderr, secret)
  }

  suspend fun frames(
    command: List<String>,
    secret: ProcessSecret? = null,
  ): FrameStream = runner.frames(command, secret)

  suspend fun probe(
    toolchain: Toolchain,
    path: String,
  ): ProbeAnswer<MediaInfo?> =
    probeLock.withLock {
      val stamp = stampOf(path)
      probes[path]?.valueAt(stamp)?.let { return@withLock ProbeAnswer.Answered(it) }
      read(toolchain, path, stamp).also { read -> read.held?.let { probes[path] = Stamped(stamp, it) } }
    }

  suspend fun colorRead(
    toolchain: Toolchain,
    path: String,
  ): ProbeAnswer<ColorRead?> =
    probeLock.withLock {
      val stamp = stampOf(path)
      colorReads[path]?.valueAt(stamp)?.let { return@withLock ProbeAnswer.Answered(it) }
      when (val read = readStreams(toolchain, path, stamp, ProbeOperation.COLOR_READ)) {
        is ProbeAnswer.Expired -> read
        is ProbeAnswer.Answered -> ProbeAnswer.Answered(colorReads[path]?.valueAt(stamp))
      }
    }

  suspend fun sourceStart(
    toolchain: Toolchain,
    path: String,
  ): ProbeAnswer<SourceStart?> =
    probeLock.withLock {
      val stamp = stampOf(path)
      sourceStarts[path]?.valueAt(stamp)?.let { return@withLock ProbeAnswer.Answered(it) }
      when (val read = readStreams(toolchain, path, stamp, ProbeOperation.SOURCE_PROBE)) {
        is ProbeAnswer.Expired -> read
        is ProbeAnswer.Answered -> ProbeAnswer.Answered(sourceStarts[path]?.valueAt(stamp))
      }
    }

  suspend fun firstFrame(
    toolchain: Toolchain,
    path: String,
    layered: Boolean = false,
  ): ProbeAnswer<FirstFrame> =
    firstFrameLock.withLock {
      val stamp = stampOf(path)
      firstFrames[path]?.valueAt(stamp)?.let { return@withLock ProbeAnswer.Answered(it) }
      firstFrameSpawns++
      val timeout = deadline(Duration.ZERO)
      val arguments = if (layered) layeredFirstFrameArguments(toolchain, path) else firstFrameArguments(toolchain, path)
      val output = capture(arguments, timeout)
      if (output.timedOut) return@withLock expired(ProbeOperation.FIRST_FRAME_DECODE, timeout)
      val ran = output.started && output.exitCode == 0
      val found =
        when {
          layered -> parseLayeredFirstFrame(output.stdout, output.stderr)
          ran -> parseFirstFrame(output.stdout, output.stderr)
          else -> FirstFrame.Damaged
        }
      ProbeAnswer.Answered(found.also { firstFrames[path] = Stamped(stamp, it) })
    }

  suspend fun syncSampleAtOrBefore(
    toolchain: Toolchain,
    path: String,
    at: Duration,
  ): ProbeAnswer<Duration?> =
    syncSampleLock.withLock {
      val key = Triple(path, stampOf(path), at)
      if (syncSamples.containsKey(key)) return@withLock ProbeAnswer.Answered(syncSamples[key])
      readSyncSample(toolchain, path, at).also { if (it is ProbeAnswer.Answered) syncSamples[key] = it.value }
    }

  suspend fun syncNeighbours(
    toolchain: Toolchain,
    path: String,
    ask: KeyAsk,
  ): ProbeAnswer<SyncNeighbours?> =
    neighbourLock.withLock {
      val stamp = stampOf(path)
      val held = neighbourReads.remove(path)?.valueAt(stamp) ?: KeyWindows()
      neighbourReads[path] = Stamped(stamp, held)
      while (neighbourReads.size > MAX_NEIGHBOUR_FILES) neighbourReads.remove(neighbourReads.keys.first())
      if (held.covers(ask)) return@withLock ProbeAnswer.Answered(held.neighbours(ask))
      syncNeighbourSpawns++
      val timeout = deadline(ask.to - ask.from)
      val output = capture(syncNeighboursArguments(toolchain, path, ask.from, ask.to), timeout)
      if (output.timedOut) return@withLock expired(ProbeOperation.SYNC_SAMPLE_READ, timeout)
      if (!output.started || output.exitCode != 0) return@withLock ProbeAnswer.Answered(null)
      held.add(ask.from..ask.to, parseKeyPackets(output.stdout))
      ProbeAnswer.Answered(held.neighbours(ask))
    }

  suspend fun passRead(
    toolchain: Toolchain,
    path: String,
    start: SourceStart,
    effectiveStart: Duration,
    relIn: Duration?,
    opening: Duration,
    end: Duration,
    stream: PassStream,
  ): ProbeAnswer<PassRead> =
    passLock.withLock {
      val key = PassKey(path, stampOf(path), start.format, effectiveStart, relIn, opening, end, stream)
      passReads.remove(key)?.let {
        passReads[key] = it
        return@withLock ProbeAnswer.Answered(it)
      }
      if (relIn != null) {
        val seeking = PassListing.seeking(effectiveStart, relIn)
        val landed =
          when (val listed = listPass(toolchain, path, seeking, opening, end, stream)) {
            is ProbeAnswer.Expired -> return@withLock listed
            is ProbeAnswer.Answered -> listed.value?.takeIf { it.landed }
          }
        if (landed != null) return@withLock ProbeAnswer.Answered(seeking.read(landed).also { hold(key, it) })
      }
      val whole = PassListing.whole(start.format, effectiveStart)
      when (val listed = listPass(toolchain, path, whole, opening, end, stream)) {
        is ProbeAnswer.Expired -> {
          listed
        }
        is ProbeAnswer.Answered -> {
          ProbeAnswer.Answered(
            whole.read(listed.value).also { if (listed.value != null) hold(key, it) },
          )
        }
      }
    }

  suspend fun copyPackets(
    toolchain: Toolchain,
    path: String,
    from: Duration,
    to: Duration,
  ): CopyPacketRead =
    copyPacketLock.withLock {
      val stamp = stampOf(path)
      copyPacketReads[path]
        ?.takeIf { it.stamp == stamp && it.from == from && it.to == to }
        ?.let { return@withLock CopyPacketRead.Read(it.packets) }
      readCopyPackets(toolchain, path, from, to).also {
        if (it is CopyPacketRead.Read) copyPacketReads[path] = PacketWindow(stamp, from, to, it.packets)
      }
    }

  suspend fun heldCopyPacketReads(): Int = copyPacketLock.withLock { copyPacketReads.size }

  private suspend fun stampOf(path: String): FileStamp? = withContext(Dispatchers.IO) { fileStampOf(path) }

  private data class PassKey(
    val path: String,
    val stamp: FileStamp?,
    val formatStart: Duration,
    val effectiveStart: Duration,
    val relIn: Duration?,
    val opening: Duration,
    val end: Duration,
    val stream: PassStream,
  )

  private fun hold(
    key: PassKey,
    read: PassRead,
  ) {
    passReads[key] = read
    while (passReads.size > MAX_PASS_READS) passReads.remove(passReads.keys.first())
  }

  private suspend fun listPass(
    toolchain: Toolchain,
    path: String,
    listing: PassListing,
    opening: Duration,
    end: Duration,
    stream: PassStream,
  ): ProbeAnswer<ProvenEntry?> {
    passProbeSpawns++
    val listedEnd = listing.listed(end)
    val timeout = deadline((listedEnd + PASS_PROBE_MARGIN).coerceAtLeast(Duration.ZERO))
    val cap = passPacketCap(end)
    val packets = mutableListOf<PassPacket>()
    val code =
      withContext(Dispatchers.IO) {
        val scratch =
          try {
            Scratch.create()
          } catch (_: IOException) {
            return@withContext null
          }
        try {
          val entry = ConcatEntry(listablePath(path), inpoint = listing.inpoint)
          val list = scratch.write(concatListText(listOf(entry)).encodeToByteArray(), LIST_EXTENSION)
          runner.run(
            passProbeArguments(toolchain, list, listedEnd),
            timeout,
            onStdout = { line ->
              parsePassPacket(line)?.let { packets += it }
              if (packets.size > cap) throw PacketCapReached()
            },
            onStderr = {},
          )
        } catch (_: IOException) {
          null
        } catch (_: PacketCapReached) {
          null
        } finally {
          scratch.delete()
        }
      } ?: return ProbeAnswer.Answered(null)
    if (code == TIMED_OUT) return expired(PASS_PACKET_READ, timeout)
    if (code != 0) return ProbeAnswer.Answered(null)
    return ProbeAnswer.Answered(provenEntry(packets, listing.listed(opening), listedEnd, stream))
  }

  private class PacketWindow(
    val stamp: FileStamp?,
    val from: Duration,
    val to: Duration,
    val packets: List<CopyPacket>,
  )

  private class Stamped<T>(
    val stamp: FileStamp?,
    val value: T,
  ) {
    fun valueAt(current: FileStamp?): T? = value.takeIf { stamp == current }
  }

  class ColorRead(
    val sdColor: SdColor?,
    val frame: DecodedFrame,
  ) {
    val isTaggedBt709: Boolean = frame.matrix == BT709_MATRIX

    val isUntagged: Boolean = frame.matrix == null || frame.matrix == UNTAGGED_MATRIX

    val decodesToTailFormat: Boolean = frame.pixelFormat == TAIL_PIXEL_FORMAT
  }

  private val ProbeAnswer<MediaInfo?>.held: MediaInfo? get() = (this as? ProbeAnswer.Answered)?.value

  private fun colorReadOf(stdout: String): ColorRead = ColorRead(parseSdColor(stdout), parseDecodedFrame(stdout))

  private fun holdStreams(
    path: String,
    stamp: FileStamp?,
    stdout: String,
  ) {
    colorReads[path] = Stamped(stamp, colorReadOf(stdout))
    parseSourceStart(stdout)?.let { sourceStarts[path] = Stamped(stamp, it) }
    parseLayerRead(stdout)?.let { layerReads[path] = Stamped(stamp, it) }
  }

  private suspend fun readStreams(
    toolchain: Toolchain,
    path: String,
    stamp: FileStamp?,
    operation: String,
  ): ProbeAnswer<Boolean> {
    sdColorSpawns++
    val timeout = deadline(Duration.ZERO)
    val output = capture(listOf(toolchain.ffprobe) + PROBE_ARGUMENTS + path, timeout)
    if (output.timedOut) return expired(operation, timeout)
    val ran = output.started && output.exitCode == 0
    if (ran) holdStreams(path, stamp, output.stdout)
    return ProbeAnswer.Answered(ran)
  }

  suspend fun reprobe(
    toolchain: Toolchain,
    path: String,
  ): ProbeAnswer<MediaInfo?> =
    probeLock.withLock {
      copyPacketLock.withLock { copyPacketReads.remove(path) }
      val stamp = stampOf(path)
      read(toolchain, path, stamp, ProbeOperation.OUTPUT_PROBE).also {
        val held = it.held
        if (held == null) {
          probes.remove(path)
          colorReads.remove(path)
          sourceStarts.remove(path)
          layerReads.remove(path)
        } else {
          probes[path] = Stamped(stamp, held)
        }
      }
    }

  private suspend fun read(
    toolchain: Toolchain,
    path: String,
    stamp: FileStamp?,
    operation: String = ProbeOperation.SOURCE_PROBE,
  ): ProbeAnswer<MediaInfo?> {
    probeSpawns++
    val timeout = deadline(Duration.ZERO)
    val output = capture(listOf(toolchain.ffprobe) + PROBE_ARGUMENTS + path, timeout)
    if (output.timedOut) return expired(operation, timeout)
    if (!output.started || output.exitCode != 0) return ProbeAnswer.Answered(null)
    holdStreams(path, stamp, output.stdout)
    return ProbeAnswer.Answered(parseMediaInfo(output.stdout, movieLengthAt(path)))
  }

  private suspend fun readSyncSample(
    toolchain: Toolchain,
    path: String,
    at: Duration,
  ): ProbeAnswer<Duration?> {
    syncSampleSpawns++
    val timeout = deadline(SYNC_SAMPLE_WINDOW)
    val output = capture(syncSampleArguments(toolchain, path, at), timeout)
    if (output.timedOut) return expired(ProbeOperation.SYNC_SAMPLE_READ, timeout)
    return ProbeAnswer.Answered(
      if (output.started && output.exitCode == 0) parseSyncSample(output.stdout, at) else null,
    )
  }

  private suspend fun readCopyPackets(
    toolchain: Toolchain,
    path: String,
    from: Duration,
    to: Duration,
  ): CopyPacketRead {
    copyPacketSpawns++
    val cap = copyPacketCap(from, to)
    val timeout = deadline(copyPacketSpan(from, to))
    val packets = mutableListOf<CopyPacket>()
    val code =
      try {
        runner.run(
          copyPacketArguments(toolchain, path, from, to),
          timeout,
          onStdout = { line ->
            parseCopyPacket(line)?.let { packets += it }
            if (packets.size > cap) throw PacketCapReached()
          },
          onStderr = {},
        )
      } catch (_: PacketCapReached) {
        return CopyPacketRead.Failed(packetCapReason(cap, from, to))
      }
    return when (code) {
      0 -> {
        CopyPacketRead.Read(packets)
      }
      TIMED_OUT -> {
        CopyPacketRead.Expired(
          ProbeOperation.COPY_PACKET_READ,
          timeout,
          probeExpiredReason(FFPROBE, timeout),
        )
      }
      else -> {
        CopyPacketRead.Failed(UNLISTED_PACKETS)
      }
    }
  }

  private fun expired(
    operation: String,
    timeout: Duration,
  ): ProbeAnswer.Expired = ProbeAnswer.Expired(operation, timeout, probeExpiredReason(FFPROBE, timeout))

  private class PacketCapReached : RuntimeException()

  suspend fun probeSource(path: String): ProbeOutcome =
    when (val result = toolchain()) {
      is ToolchainResult.Unavailable -> {
        ProbeOutcome.NoToolchain(result.error)
      }
      is ToolchainResult.Available -> {
        when (val read = probe(result.toolchain, path)) {
          is ProbeAnswer.Expired -> ProbeOutcome.Expired(read.operation, read.deadline, read.reason)
          is ProbeAnswer.Answered -> read.value?.let { decoded(result.toolchain, path, it) } ?: ProbeOutcome.Unreadable
        }
      }
    }

  private suspend fun decoded(
    toolchain: Toolchain,
    path: String,
    info: MediaInfo,
  ): ProbeOutcome {
    val probed = info.video ?: return ProbeOutcome.Read(info)
    val kept = withKeptAlpha(toolchain, path, info)
    val layered = isLayered(path, probed.codec.kind)
    return when (val decode = firstFrame(toolchain, path, layered)) {
      is ProbeAnswer.Expired -> {
        ProbeOutcome.Expired(decode.operation, decode.deadline, decode.reason)
      }
      is ProbeAnswer.Answered -> {
        when (decode.value) {
          FirstFrame.Decodes -> ProbeOutcome.Read(kept)
          FirstFrame.DecodesWithAlpha -> ProbeOutcome.Read(kept.keepingAlpha())
          FirstFrame.Damaged -> ProbeOutcome.Undecodable(layered, toolchain.version)
          FirstFrame.NoDecoder -> ProbeOutcome.NoDecoder(kept, probed.codec.name)
        }
      }
    }
  }

  private suspend fun isLayered(
    path: String,
    codec: CodecKind,
  ): Boolean =
    codec == CodecKind.Hevc && (probeLock.withLock { layerReads[path]?.valueAt(stampOf(path)) }?.viewCount ?: 0) >= 2

  private suspend fun withKeptAlpha(
    toolchain: Toolchain,
    path: String,
    info: MediaInfo,
  ): MediaInfo = info.withLibvpxAlpha(probeLock.withLock { layerReads[path]?.valueAt(stampOf(path)) }, toolchain)

  companion object {
    private const val BT709_MATRIX = "bt709"
    private const val UNTAGGED_MATRIX = "unknown"
    private const val TAIL_PIXEL_FORMAT = "yuv420p"
    private const val FFPROBE = "ffprobe"

    const val MAX_RUNTIMES = 8

    const val MAX_PASS_READS = 64

    val MAX_NEIGHBOUR_FILES = 32
    private const val LIST_EXTENSION = "ffconcat"

    private val runtimes = LinkedHashMap<Pair<FfmpegConfig, FfmpegBinaries?>, FfmpegRuntime>()

    fun of(
      config: FfmpegConfig,
      binaries: FfmpegBinaries? = null,
    ): FfmpegRuntime =
      exclusively {
        val key = config to binaries
        runtimes.remove(key)?.also { runtimes[key] = it }
          ?: FfmpegRuntime(config, binaries = binaries).also {
            runtimes[key] = it
            while (runtimes.size > MAX_RUNTIMES) runtimes.remove(runtimes.keys.first())
          }
      }

    fun unshared(
      config: FfmpegConfig,
      bytesRoot: BytesRoot = DEFAULT_BYTES_ROOT,
      bindFeeds: (List<LiveFeedRequest>) -> LiveBinding = ::bindLiveFeeds,
      deadline: (window: Duration) -> Duration = ::probeDeadline,
      runner: ProcessRunner = ProcessRunner(),
      binaries: FfmpegBinaries? = null,
      bindMotion: (Toolchain, Int) -> MotionChannels? = ::bindMotionChannels,
    ): FfmpegRuntime = FfmpegRuntime(config, bytesRoot, bindFeeds, deadline, runner, binaries, bindMotion)
  }
}
