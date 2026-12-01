package dev.jordond.filmstrip.ffmpeg.internal

import dev.jordond.filmstrip.CapabilitiesResult
import dev.jordond.filmstrip.FilmstripError
import dev.jordond.filmstrip.capability.DeviceCapabilities
import dev.jordond.filmstrip.ffmpeg.FfmpegBinaries
import dev.jordond.filmstrip.ffmpeg.FfmpegConfig
import dev.jordond.filmstrip.ffmpeg.internal.FfmpegRuntime.Companion.of
import dev.jordond.filmstrip.ffmpeg.internal.lowering.ConcatEntry
import dev.jordond.filmstrip.ffmpeg.internal.lowering.SdColor
import dev.jordond.filmstrip.ffmpeg.internal.lowering.concatListText
import dev.jordond.filmstrip.ffmpeg.internal.lowering.listablePath
import dev.jordond.filmstrip.ffmpeg.internal.probe.FirstFrame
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
import dev.jordond.filmstrip.ffmpeg.internal.probe.movieLengthAt
import dev.jordond.filmstrip.ffmpeg.internal.probe.packetCapReason
import dev.jordond.filmstrip.ffmpeg.internal.probe.parseCopyPacket
import dev.jordond.filmstrip.ffmpeg.internal.probe.parseFirstFrame
import dev.jordond.filmstrip.ffmpeg.internal.probe.parseMediaInfo
import dev.jordond.filmstrip.ffmpeg.internal.probe.parsePassPacket
import dev.jordond.filmstrip.ffmpeg.internal.probe.parseSdColor
import dev.jordond.filmstrip.ffmpeg.internal.probe.parseSourceStart
import dev.jordond.filmstrip.ffmpeg.internal.probe.parseSyncSample
import dev.jordond.filmstrip.ffmpeg.internal.probe.parseVideoMatrix
import dev.jordond.filmstrip.ffmpeg.internal.probe.parseVideoPixelFormat
import dev.jordond.filmstrip.ffmpeg.internal.probe.passPacketCap
import dev.jordond.filmstrip.ffmpeg.internal.probe.passProbeArguments
import dev.jordond.filmstrip.ffmpeg.internal.probe.provenEntry
import dev.jordond.filmstrip.ffmpeg.internal.probe.syncSampleArguments
import dev.jordond.filmstrip.ffmpeg.internal.process.BytesRoot
import dev.jordond.filmstrip.ffmpeg.internal.process.DEFAULT_BYTES_ROOT
import dev.jordond.filmstrip.ffmpeg.internal.process.FileStamp
import dev.jordond.filmstrip.ffmpeg.internal.process.FrameStream
import dev.jordond.filmstrip.ffmpeg.internal.process.LiveBinding
import dev.jordond.filmstrip.ffmpeg.internal.process.LiveFeedRequest
import dev.jordond.filmstrip.ffmpeg.internal.process.ProbeAnswer
import dev.jordond.filmstrip.ffmpeg.internal.process.ProcessOutput
import dev.jordond.filmstrip.ffmpeg.internal.process.ProcessRunner
import dev.jordond.filmstrip.ffmpeg.internal.process.Scratch
import dev.jordond.filmstrip.ffmpeg.internal.process.TIMED_OUT
import dev.jordond.filmstrip.ffmpeg.internal.process.Toolchain
import dev.jordond.filmstrip.ffmpeg.internal.process.ToolchainLocator
import dev.jordond.filmstrip.ffmpeg.internal.process.ToolchainResult
import dev.jordond.filmstrip.ffmpeg.internal.process.bindLiveFeeds
import dev.jordond.filmstrip.ffmpeg.internal.process.exclusively
import dev.jordond.filmstrip.ffmpeg.internal.process.fileStampOf
import dev.jordond.filmstrip.ffmpeg.internal.process.probeDeadline
import dev.jordond.filmstrip.ffmpeg.internal.process.probeExpiredReason
import dev.jordond.filmstrip.media.MediaInfo
import dev.jordond.filmstrip.transform.internal.ProbeOperation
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

/**
 * The binaries, and what has already been asked of them.
 *
 * One per distinct [FfmpegConfig], shared by the export engine, the prober and the preview pump.
 * Sharing is the point: resolving the toolchain costs three spawns for the version banner, the
 * filter list and the encoder list, probing a source costs another, and measuring the encoder
 * ladder costs one encode per encoder the build carries. Build one through [of].
 */
internal class FfmpegRuntime private constructor(
  val config: FfmpegConfig,
  val bytesRoot: BytesRoot = DEFAULT_BYTES_ROOT,
  val bindFeeds: (List<LiveFeedRequest>) -> LiveBinding = ::bindLiveFeeds,
  val deadline: (window: Duration) -> Duration = ::probeDeadline,
  private val runner: ProcessRunner = ProcessRunner(),
  val binaries: FfmpegBinaries? = null,
) {
  private val locator = ToolchainLocator(config, runner, deadline(Duration.ZERO), binaries)
  private val probeLock = Mutex()
  private val probes = mutableMapOf<String, Stamped<MediaInfo>>()

  // Written beside probes by the one read that fills them, and held under the same lock.
  private val colorReads = mutableMapOf<String, Stamped<ColorRead>>()
  private val sourceStarts = mutableMapOf<String, Stamped<SourceStart>>()
  private val syncSampleLock = Mutex()
  private val syncSamples = mutableMapOf<Triple<String, FileStamp?, Duration>, Duration?>()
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

  // How many times ffprobe was actually spawned. The cache is what holds this to one per path
  // however often the same edit is lowered.
  var probeSpawns: Int = 0
    private set

  // How many times the colour read or the source start spawned ffprobe on its own, counted the same way.
  var sdColorSpawns: Int = 0
    private set

  // How many times the first frame decode was actually spawned, counted the same way.
  var firstFrameSpawns: Int = 0
    private set

  // How many times the sync-sample probe was actually spawned, counted the same way.
  var syncSampleSpawns: Int = 0
    private set

  // How many times a pass's packets were actually listed, counted the same way.
  var passProbeSpawns: Int = 0
    private set

  // How many times a copy's packets were actually read, counted the same way.
  var copyPacketSpawns: Int = 0
    private set

  // How many times the encoder ladder was actually measured, counted the same way.
  var capabilityMeasures: Int = 0
    private set

  // How many times an export's ffmpeg was spawned, so an export refused up front can be shown to
  // have started nothing.
  var streamSpawns: Int = 0
    private set

  suspend fun toolchain(): ToolchainResult = locator.toolchain()

  /**
   * What this toolchain can encode, measured by [measure] the first time it is asked for, or why it could not be.
   *
   * Held on the runtime, so every engine a process builds for its components shares one measurement
   * of the ladder. The lock is held across the measurement, so two callers arriving together measure
   * once between them. A measurement that failed is not held, so the next caller measures again.
   *
   * @param measure Runs the ladder against the toolchain this runtime resolved.
   */
  suspend fun capabilities(measure: suspend () -> CapabilitiesResult): CapabilitiesResult =
    capabilityLock.withLock {
      capabilities?.let { return@withLock CapabilitiesResult.Success(it) }
      capabilityMeasures++
      measure().also { if (it is CapabilitiesResult.Success) capabilities = it.capabilities }
    }

  /**
   * Whether [command], a test encode of one frame, exits cleanly, spawned the first time it is asked for.
   *
   * Answers are held by command, so the ladder an export reads and the one a capability measurement reads share
   * every rung they both reach. The lock is not held across the spawn, so one encoder's rung does not wait on
   * another's. A spawn still running at its deadline answers [expired] and is not held, so the next caller runs it
   * again.
   *
   * @param expired Builds the answer for a spawn stopped at the deadline it is given.
   */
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

  // An export runs as long as its media does, so it has no deadline.
  suspend fun stream(
    command: List<String>,
    onStdout: (String) -> Unit,
    onStderr: (String) -> Unit,
  ): Int {
    streamSpawns++
    return runner.run(command, Duration.INFINITE, onStdout, onStderr)
  }

  /**
   * Spawns [command] and reads its stdout as whole frames, for the preview pump.
   *
   * @throws kotlinx.io.IOException When the child never started.
   */
  suspend fun frames(command: List<String>): FrameStream = runner.frames(command)

  /**
   * Reads [path] through ffprobe, answering null when it could not be read.
   *
   * Each file read is cached by path and the file's [FileStamp], so a plan that names the same clip in several places
   * spawns one ffprobe, a re-lowering spawns none, and a file rewritten at the same path is read again. A path that
   * could not be read is not held, so the next caller asks again and finds a file that turned up since. A read still
   * running at its [deadline] is [ProbeAnswer.Expired].
   */
  suspend fun probe(
    toolchain: Toolchain,
    path: String,
  ): ProbeAnswer<MediaInfo?> =
    probeLock.withLock {
      val stamp = stampOf(path)
      probes[path]?.valueAt(stamp)?.let { return@withLock ProbeAnswer.Answered(it) }
      read(toolchain, path, stamp).also { read -> read.held?.let { probes[path] = Stamped(stamp, it) } }
    }

  /**
   * What [path]'s video stream says about its colour, answering null when [path] could not be read.
   *
   * A file [probe] read already answers from that spawn. One a registered prober answered for spawns once for this,
   * since a [MediaInfo] holds no primaries, and is cached the same way. A read still running at its [deadline] is
   * [ProbeAnswer.Expired].
   */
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

  /**
   * Where [path]'s timestamps begin, answering null when [path] could not be read.
   *
   * Answers from the spawn [probe] or [colorRead] already made for the file, and spawns once for this otherwise.
   * Cached the same way. A read still running at its [deadline] is [ProbeAnswer.Expired].
   */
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

  /**
   * What decoding the first sync sample of [path]'s video stream found. A run that fails reads as [FirstFrame.Damaged].
   *
   * Cached by path and the file's [FileStamp] like [probe], so a plan then an export decodes once. A decode still
   * running at its [deadline] is [ProbeAnswer.Expired] and is not held.
   */
  suspend fun firstFrame(
    toolchain: Toolchain,
    path: String,
  ): ProbeAnswer<FirstFrame> =
    firstFrameLock.withLock {
      val stamp = stampOf(path)
      firstFrames[path]?.valueAt(stamp)?.let { return@withLock ProbeAnswer.Answered(it) }
      firstFrameSpawns++
      val timeout = deadline(Duration.ZERO)
      val output = capture(firstFrameArguments(toolchain, path), timeout)
      if (output.timedOut) return@withLock expired(ProbeOperation.FIRST_FRAME_DECODE, timeout)
      val ran = output.started && output.exitCode == 0
      val found = if (ran) parseFirstFrame(output.stdout, output.stderr) else FirstFrame.Damaged
      ProbeAnswer.Answered(found.also { firstFrames[path] = Stamped(stamp, it) })
    }

  /**
   * The sync sample at or before [at] in [path]'s video stream, answering null when there is none.
   *
   * Cached by path, the file's [FileStamp] and cut, negatives included, so the plan, the resolve behind a preview and
   * the export of one edit read the same answer, and a file rewritten at the same path is read again. A read still
   * running at the [deadline] of [SYNC_SAMPLE_WINDOW] is [ProbeAnswer.Expired] and is not held.
   */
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

  /**
   * What one pass of a looped read of [stream] from [path] takes, proven from the packets a one entry concat list
   * hands out.
   *
   * The entry first seeks to [relIn] past [effectiveStart]. When the packet of [stream] that seek lands on is not a key
   * frame at or before [opening] the entry opens at the file's start instead, and the packets are listed once more from
   * there for the outpoint. A listing that fails, or prints more than [passPacketCap] packets, proves nothing, so the
   * pass opens at the file's start and reads to its end.
   *
   * The latest [MAX_PASS_READS] answers are held by path, the file's [FileStamp], the stream and every time given
   * here, and a failed listing is not held. A listing still running at the [deadline] of the span it reads is
   * [ProbeAnswer.Expired].
   *
   * @param start The starts [sourceStart] read for [path].
   * @param effectiveStart The file timestamp the read's source time counts from.
   * @param relIn How far into the source the entry seeks, at or before [opening], or null to open at the file's start
   * without trying a seek.
   * @param opening The source time of the first picture or sample the pass keeps.
   * @param end The source time the pass keeps nothing at or past.
   */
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

  /**
   * [path]'s video packets in decode order from [from] to [to], or why ffprobe could not list them.
   *
   * Only the latest window read for each path is held, with the file's [FileStamp], so the plan, the resolve behind a
   * preview and the export of one edit count the same packets, a file rewritten at the same path is read again, and an
   * edit whose window keeps moving holds one listing rather than one per window. A failed read is not held, so the
   * next caller asks again. A read listing more than [dev.jordond.filmstrip.transform.internal.copy.copyPacketCap]
   * packets is stopped there and fails naming the cap, and one still running at the [deadline] of the
   * [copyPacketSpan] it reads fails naming that.
   */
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

  /**
   * How many copy packet listings this runtime holds, one at most for each path.
   */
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

  // Lists the packets the one entry list for a listing hands out, or null when ffprobe could not list them or
  // listed more than the pass's cap.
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

  // An answer read off a file, held with the stamp the file had when it was read.
  private class Stamped<T>(
    val stamp: FileStamp?,
    val value: T,
  ) {
    fun valueAt(current: FileStamp?): T? = value.takeIf { stamp == current }
  }

  /**
   * What ffprobe said about a video stream's colour.
   *
   * @property isTaggedBt709 Whether the stream is tagged BT.709.
   * @property decodesToTailFormat Whether the stream decodes to the plain 4:2:0 a clip's tail ends on.
   */
  class ColorRead(
    val sdColor: SdColor?,
    matrix: String?,
    pixelFormat: String?,
  ) {
    val isTaggedBt709: Boolean = matrix == BT709_MATRIX

    val decodesToTailFormat: Boolean = pixelFormat == TAIL_PIXEL_FORMAT
  }

  // The MediaInfo a probe read answered with, which is what the cache holds for it.
  private val ProbeAnswer<MediaInfo?>.held: MediaInfo? get() = (this as? ProbeAnswer.Answered)?.value

  private fun colorReadOf(stdout: String): ColorRead =
    ColorRead(parseSdColor(stdout), parseVideoMatrix(stdout), parseVideoPixelFormat(stdout))

  // Holds everything one ffprobe listing says that a MediaInfo does not carry.
  private fun holdStreams(
    path: String,
    stamp: FileStamp?,
    stdout: String,
  ) {
    colorReads[path] = Stamped(stamp, colorReadOf(stdout))
    parseSourceStart(stdout)?.let { sourceStarts[path] = Stamped(stamp, it) }
  }

  // The listing spawned for a file probe never read, answering whether it ran.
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

  /**
   * Reads [path] again, replacing whatever was cached for it.
   *
   * For a file this process has just written, which a stamp read inside one tick of the file system's clock could take
   * for the one it replaced. The packets a copy read off the old file are dropped too.
   */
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

  // Thrown out of the line reader to stop a packet read at its cap, which also stops the child.
  private class PacketCapReached : RuntimeException()

  /**
   * Resolves the toolchain and then reads [path], for a caller that holds no [Toolchain] of its own.
   */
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
    val video = info.video ?: return ProbeOutcome.Read(info)
    return when (val decode = firstFrame(toolchain, path)) {
      is ProbeAnswer.Expired -> {
        ProbeOutcome.Expired(decode.operation, decode.deadline, decode.reason)
      }
      is ProbeAnswer.Answered -> {
        when (decode.value) {
          FirstFrame.Decodes -> ProbeOutcome.Read(info)
          FirstFrame.Damaged -> ProbeOutcome.Undecodable
          FirstFrame.NoDecoder -> ProbeOutcome.NoDecoder(info, video.codec.name)
        }
      }
    }
  }

  companion object {
    private const val BT709_MATRIX = "bt709"
    private const val TAIL_PIXEL_FORMAT = "yuv420p"
    private const val FFPROBE = "ffprobe"

    // Keyed on the config, which compares structurally, and on the binary source by what it equals, so two callers
    // that spelled the same configuration over the same source reach the same runtime. Held in use order and capped:
    // a process usually registers one configuration, and a caller that keeps spelling fresh ones drops the least
    // recently used. An evicted runtime owns no process and no handle, only the toolchain and probe answers it had
    // cached, so the next caller to name that configuration pays for those again and nothing else.
    const val MAX_RUNTIMES = 8

    // A looping track rarely holds more than a few clips, and an edit whose window keeps moving drops the oldest.
    const val MAX_PASS_READS = 64
    private const val LIST_EXTENSION = "ffconcat"

    private val runtimes = LinkedHashMap<Pair<FfmpegConfig, FfmpegBinaries?>, FfmpegRuntime>()

    /**
     * The runtime [config] resolves through over [binaries], built the first time it is asked for.
     *
     * Every backend component goes through this, so an export, a probe and a preview built from
     * the same configuration resolve the binaries once between them and share one probe cache.
     */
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

    /**
     * A runtime nothing else holds, for a caller measuring what a cold cache costs.
     */
    fun unshared(
      config: FfmpegConfig,
      bytesRoot: BytesRoot = DEFAULT_BYTES_ROOT,
      bindFeeds: (List<LiveFeedRequest>) -> LiveBinding = ::bindLiveFeeds,
      deadline: (window: Duration) -> Duration = ::probeDeadline,
      runner: ProcessRunner = ProcessRunner(),
      binaries: FfmpegBinaries? = null,
    ): FfmpegRuntime = FfmpegRuntime(config, bytesRoot, bindFeeds, deadline, runner, binaries)
  }
}
