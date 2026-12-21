package dev.jordond.filmstrip.avfoundation.internal

import dev.jordond.filmstrip.FilmstripError
import dev.jordond.filmstrip.avfoundation.internal.time.toCMTime
import dev.jordond.filmstrip.codec.AudioCodec
import dev.jordond.filmstrip.edit.TrackContent
import dev.jordond.filmstrip.edit.audioFramesOf
import dev.jordond.filmstrip.export.AudioFormat
import dev.jordond.filmstrip.failureDetail
import dev.jordond.filmstrip.internal.SourceLeases
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.media.describe
import dev.jordond.filmstrip.media.heldFor
import dev.jordond.filmstrip.transform.internal.audio.KernelChain
import dev.jordond.filmstrip.transform.internal.audio.timelineFrameOf
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedAudioEffect
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedClip
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedComposition
import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.ObjCObjectVar
import kotlinx.cinterop.alloc
import kotlinx.cinterop.convert
import kotlinx.cinterop.get
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.set
import kotlinx.cinterop.value
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import platform.AVFAudio.AVAudioEngine
import platform.AVFAudio.AVAudioEngineManualRenderingModeOffline
import platform.AVFAudio.AVAudioEngineManualRenderingStatusSuccess
import platform.AVFAudio.AVAudioFormat
import platform.AVFAudio.AVAudioPCMBuffer
import platform.AVFAudio.AVAudioSourceNode
import platform.AVFAudio.AVAudioUnitTimePitch
import platform.AVFAudio.AVFormatIDKey
import platform.AVFAudio.AVLinearPCMBitDepthKey
import platform.AVFAudio.AVLinearPCMIsBigEndianKey
import platform.AVFAudio.AVLinearPCMIsFloatKey
import platform.AVFAudio.AVLinearPCMIsNonInterleavedKey
import platform.AVFAudio.AVNumberOfChannelsKey
import platform.AVFAudio.AVSampleRateKey
import platform.AVFoundation.AVAssetReader
import platform.AVFoundation.AVAssetReaderStatusFailed
import platform.AVFoundation.AVAssetReaderTrackOutput
import platform.AVFoundation.AVAssetTrack
import platform.AVFoundation.AVMediaTypeAudio
import platform.AVFoundation.AVURLAsset
import platform.AVFoundation.tracksWithMediaType
import platform.CoreAudioTypes.kAudioFormatLinearPCM
import platform.CoreMedia.CMTimeRangeMake
import platform.Foundation.NSDate
import platform.Foundation.NSError
import platform.Foundation.NSFileManager
import platform.Foundation.NSFileModificationDate
import platform.Foundation.NSFileSystemFreeSize
import platform.Foundation.NSNumber
import platform.Foundation.NSURL
import platform.Foundation.NSUUID
import platform.Foundation.dateWithTimeIntervalSinceNow
import platform.Foundation.timeIntervalSinceDate
import kotlin.time.Duration

internal class AudioStretchFailure(
  val error: FilmstripError,
) : Exception(error.message)

internal class ClipAudioRender(
  val clip: ResolvedClip,
  val track: AVAssetTrack,
  val path: String,
  val sampleRate: Int,
  val channels: Int,
  val effects: List<ResolvedAudioEffect> = emptyList(),
) {
  val frames: Long get() = audioFramesOf(clip.outputDuration, sampleRate)

  val float: Boolean get() = effects.isNotEmpty()

  val bytesPerSample: Int get() = if (float) FLOAT_BYTES_PER_SAMPLE else INT16_BYTES_PER_SAMPLE
}

@OptIn(ExperimentalForeignApi::class)
internal class StretchedAudio(
  root: String,
  private val bakesEffects: Boolean = false,
  private val render: suspend (ClipAudioRender) -> Unit = ::renderClipAudio,
) {
  private val root = root.trimEnd('/')
  private val directory = "${this.root}/$DIRECTORY_PREFIX${NSUUID().UUIDString}"
  private val rendered = mutableMapOf<ResolvedClip, AVAssetTrack>()

  private val assets = mutableListOf<AVURLAsset>()

  fun trackOf(clip: ResolvedClip): AVAssetTrack? = rendered[clip]

  fun mayRender(resolved: ResolvedComposition): Boolean =
    resolved.output.audioFormat != null &&
      resolved.output.audioCodec != AudioCodec.None &&
      resolved.clipsToRender().isNotEmpty()

  suspend fun renderAll(
    resolved: ResolvedComposition,
    bytesRoot: String,
    leases: SourceLeases,
  ) {
    val format = resolved.output.audioFormat
    if (format == null || resolved.output.audioCodec == AudioCodec.None) return

    val renders =
      resolved
        .clipsToRender()
        .mapIndexedNotNull { index, clip ->
          val asset = AVURLAsset(uRL = clip.source.toNSURL(leases, bytesRoot), options = null)
          asset.audioTrackOf(clip)?.let {
            assets += asset
            val effects = if (bakesEffects) clip.audioEffects else emptyList()
            ClipAudioRender(clip, it, "$directory/$index.caf", format.sampleRate, format.channelCount, effects)
          }
        }
    if (renders.isEmpty()) return

    sweepAbandoned()
    prepareDirectory(renders.sumOf { it.frames * it.channels * it.bytesPerSample })
    renders.forEach { each ->
      render(each)
      rendered[each.clip] = openRendered(each)
    }
  }

  private fun ResolvedComposition.clipsToRender(): List<ResolvedClip> =
    tracks
      .filter { it.content != TrackContent.Video }
      .flatMap { it.clips }
      .filter { it.source.heldFor == null }
      .filter { it.speed.constantFactor != 1.0 || (bakesEffects && it.audioEffects.isNotEmpty()) }

  fun discard() {
    rendered.clear()
    assets.clear()
    NSFileManager.defaultManager.removeItemAtPath(directory, error = null)
  }

  private fun sweepAbandoned() {
    val manager = NSFileManager.defaultManager
    val now = NSDate()
    manager
      .contentsOfDirectoryAtPath(root, error = null)
      .orEmpty()
      .filterIsInstance<String>()
      .filter { it.startsWith(DIRECTORY_PREFIX) }
      .forEach { name ->
        val path = "$root/$name"
        val modified = manager.attributesOfItemAtPath(path, error = null)?.get(NSFileModificationDate) as? NSDate
        if (modified != null && now.timeIntervalSinceDate(modified) > ABANDONED_AFTER_SECONDS) {
          manager.removeItemAtPath(path, error = null)
        }
      }
  }

  private fun prepareDirectory(requiredBytes: Long) {
    val manager = NSFileManager.defaultManager
    val created =
      manager.createDirectoryAtPath(directory, withIntermediateDirectories = true, attributes = null, error = null)
    if (!created) {
      throw AudioStretchFailure(
        FilmstripError.Underlying(
          null,
          "A clip's audio could not be rendered because $directory could not be created.",
        ),
      )
    }
    val free =
      (manager.attributesOfFileSystemForPath(directory, error = null)?.get(NSFileSystemFreeSize) as? NSNumber)
        ?.longLongValue ?: return
    if (free < requiredBytes) {
      throw AudioStretchFailure(
        FilmstripError.InsufficientStorage(
          requiredBytes,
          "Rendering this export's audio needs about $requiredBytes bytes and $free are free.",
        ),
      )
    }
  }

  private fun openRendered(render: ClipAudioRender): AVAssetTrack {
    val asset = AVURLAsset(uRL = NSURL.fileURLWithPath(render.path), options = null)
    assets += asset
    return asset.tracksWithMediaType(AVMediaTypeAudio).firstOrNull() as? AVAssetTrack
      ?: throw AudioStretchFailure(
        FilmstripError.Underlying(
          null,
          "The rendered audio of ${render.clip.source.describe()} could not be read back.",
        ),
      )
  }

  companion object {
    const val DIRECTORY_PREFIX: String = "filmstrip-stretch-"

    private const val ABANDONED_AFTER_SECONDS = 24.0 * 60.0 * 60.0
  }
}

internal fun stretchReaderSettings(
  sampleRate: Int,
  channels: Int,
): Map<Any?, Any?> =
  mapOf(
    AVFormatIDKey to kAudioFormatLinearPCM,
    AVSampleRateKey to sampleRate.toDouble(),
    AVNumberOfChannelsKey to channels,
    AVLinearPCMBitDepthKey to FLOAT_BIT_DEPTH,
    AVLinearPCMIsFloatKey to true,
    AVLinearPCMIsBigEndianKey to false,
    AVLinearPCMIsNonInterleavedKey to true,
  )

@OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)
internal suspend fun renderClipAudio(render: ClipAudioRender): Unit =
  withContext(Dispatchers.IO) {
    val source = render.clip.source.describe()
    val format =
      AVAudioFormat(standardFormatWithSampleRate = render.sampleRate.toDouble(), channels = render.channels.convert())
    val effects = if (render.effects.isEmpty()) null else BakedEffects(render)
    val block = AVAudioPCMBuffer(pCMFormat = format, frameCapacity = RENDER_BLOCK_FRAMES)
    var file: StretchFile? = null
    try {
      val written = StretchFile(render.path, format, render.channels, render.float, source).also { file = it }
      val emit = { filled: AVAudioPCMBuffer ->
        effects?.process(filled)
        if (filled.frameLength > 0u) written.write(filled)
      }
      if (render.clip.speed.steps.size == 1) {
        renderSteady(render, format, block, source, emit)
      } else {
        renderSteps(render, format, block, source, emit)
      }
      while (effects?.drain(block) == true) {
        ensureActive()
        written.write(block)
      }
    } finally {
      file?.close()
    }
  }

@OptIn(ExperimentalForeignApi::class)
private suspend fun renderSteady(
  render: ClipAudioRender,
  format: AVAudioFormat,
  block: AVAudioPCMBuffer,
  source: String,
  emit: (AVAudioPCMBuffer) -> Unit,
) {
  val factor =
    render.clip.speed.steps
      .single()
      .factor
  reading(render, render.clip.start, render.clip.sourceDuration, format, source) { feed, reader ->
    val engine = if (factor == 1.0) null else AVAudioEngine()
    try {
      engine?.stretches(feed, format, factor, source)
      var read = 0L
      while (read < render.frames) {
        ensureActive()
        val want = minOf(RENDER_BLOCK_FRAMES.toLong(), render.frames - read).toUInt()
        if (engine == null) {
          block.frameLength = want
          feed.fill(null, want, block.mutableAudioBufferList)
        } else {
          engine.renderBlock(want, block, source)
        }
        read += block.frameLength.toLong()
        emit(block)
        feed.failedStatus?.let { throw AudioStretchFailure(refused(source, it)) }
        if (reader.status == AVAssetReaderStatusFailed) unreadable(source)
      }
    } finally {
      engine?.stop()
    }
  }
}

@OptIn(ExperimentalForeignApi::class)
internal suspend fun <T> reading(
  render: ClipAudioRender,
  from: Duration,
  length: Duration,
  format: AVAudioFormat,
  source: String,
  work: suspend CoroutineScope.(DecodedFeed, AVAssetReader) -> T,
): T =
  coroutineScope {
    val decode = AVAssetReaderTrackOutput(render.track, stretchReaderSettings(render.sampleRate, render.channels))
    val reader =
      AVAssetReader.assetReaderWithAsset(render.track.asset ?: unreadable(source), error = null) ?: unreadable(source)
    reader.timeRange = CMTimeRangeMake(from.toCMTime(), length.toCMTime())
    reader.addOutput(decode)
    if (!reader.startReading()) unreadable(source)
    val stopsReading =
      launch {
        try {
          awaitCancellation()
        } finally {
          reader.cancelReading()
        }
      }
    try {
      work(DecodedFeed(decode, format), reader)
    } finally {
      withContext(NonCancellable) { stopsReading.cancelAndJoin() }
    }
  }

@OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)
internal fun AVAudioEngine.stretches(
  feed: DecodedFeed,
  format: AVAudioFormat,
  speed: Double,
  source: String,
) {
  val node = AVAudioSourceNode(format, renderBlock = { silence, _, frames, list -> feed.fill(silence, frames, list) })
  val timePitch = AVAudioUnitTimePitch().apply { rate = speed.toFloat() }
  attachNode(node)
  attachNode(timePitch)
  connect(node, to = timePitch, format = format)
  connect(timePitch, to = mainMixerNode, format = format)
  memScoped {
    val failure = alloc<ObjCObjectVar<NSError?>>()
    val started =
      enableManualRenderingMode(AVAudioEngineManualRenderingModeOffline, format, RENDER_BLOCK_FRAMES, failure.ptr) &&
        startAndReturnError(failure.ptr)
    if (!started) throw AudioStretchFailure(refused(source, failure.value?.code?.toInt()))
  }
}

@OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)
internal fun AVAudioEngine.renderBlock(
  frames: UInt,
  block: AVAudioPCMBuffer,
  source: String,
) {
  memScoped {
    val failure = alloc<ObjCObjectVar<NSError?>>()
    val status = renderOffline(frames, toBuffer = block, error = failure.ptr)
    if (status != AVAudioEngineManualRenderingStatusSuccess || block.frameLength == 0u) {
      throw AudioStretchFailure(refused(source, failure.value?.code?.toInt() ?: status.toInt()))
    }
  }
}

@OptIn(ExperimentalForeignApi::class)
private class BakedEffects(
  render: ClipAudioRender,
) {
  private val channels = render.channels
  private val samples = FloatArray(RENDER_BLOCK_FRAMES.toInt() * channels)
  private val chain =
    running {
      val format = AudioFormat(render.sampleRate, channels)
      KernelChain(
        kernels = render.effects.map { it.effect.newKernel(format) },
        channels = channels,
        start = timelineFrameOf(render.clip.span.start, render.sampleRate),
        maxFrames = RENDER_BLOCK_FRAMES.toInt(),
      )
    }

  fun process(block: AVAudioPCMBuffer) {
    val frames = block.frameLength.toInt()
    val planes = block.floatChannelData ?: return
    for (channel in 0 until channels) {
      val plane = planes[channel] ?: continue
      for (frame in 0 until frames) samples[frame * channels + channel] = plane[frame]
    }
    store(block, running { chain.process(samples, frames) })
  }

  fun drain(block: AVAudioPCMBuffer): Boolean {
    val frames = running { chain.drain(samples, RENDER_BLOCK_FRAMES.toInt()) }
    store(block, frames)
    return frames > 0
  }

  private fun store(
    block: AVAudioPCMBuffer,
    frames: Int,
  ) {
    block.frameLength = frames.toUInt()
    val planes = block.floatChannelData ?: return
    for (channel in 0 until channels) {
      val plane = planes[channel] ?: continue
      for (frame in 0 until frames) plane[frame] = samples[frame * channels + channel]
    }
  }

  private inline fun <T> running(work: () -> T): T =
    try {
      work()
    } catch (broken: Exception) {
      val reason = "$CLIP_EFFECTS_NOT_RUN ${broken.failureDetail()}"
      throw AudioStretchFailure(FilmstripError.Underlying(null, reason))
    }
}

internal fun unreadable(source: String): Nothing =
  throw AudioStretchFailure(
    FilmstripError.SourceUnreadable(source, "The audio of $source could not be read to render it."),
  )

internal fun refused(
  source: String,
  code: Int?,
): FilmstripError =
  FilmstripError.Underlying(
    code,
    "AVAudioEngine could not stretch the audio of $source to its speed.",
  )

private const val FLOAT_BIT_DEPTH = 32
