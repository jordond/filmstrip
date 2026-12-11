package dev.jordond.filmstrip.ffmpeg.internal.lowering

import dev.jordond.filmstrip.edit.TrackContent
import dev.jordond.filmstrip.effect.StillRepeat
import dev.jordond.filmstrip.ffmpeg.internal.motion.RawFormat
import dev.jordond.filmstrip.ffmpeg.internal.probe.SourceStart
import dev.jordond.filmstrip.ffmpeg.internal.probe.libvpxAlphaDecoder
import dev.jordond.filmstrip.ffmpeg.internal.process.BytesRoot
import dev.jordond.filmstrip.ffmpeg.internal.process.readablePath
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.media.describe
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedClip
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedComposition
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedHdr
import kotlin.time.Duration

internal const val LOOK_DECODER_THREADS: Int = 1

internal class ClipBranches(
  private val negotiated: ResolvedComposition,
  private val graph: FilterGraphBuilder,
  private val inputs: MutableList<InputSpec>,
  private val bytesRoot: BytesRoot,
  loopedReads: Map<LoopedKey, LoopedSource>,
  private val decoderThreads: Int?,
  private val stills: Map<StillAsk, ReadStill> = emptyMap(),
  private val pixelFormat: String = "yuv420p",
  private val decodes: Map<MediaSource, DecodedFrame> = emptyMap(),
  private val starts: Map<MediaSource, SourceStart> = emptyMap(),
  private val skips: (trackIndex: Int, clipIndex: Int) -> Boolean = { _, _ -> false },
) {
  private val tracks = negotiated.tracks
  private val frameRate = negotiated.output.frameRate

  private val clipInput = mutableListOf<Map<Int, Int>>()
  private val stillInput = mutableMapOf<Pair<Int, StillAsk>, Int>()
  private val stillPads = mutableMapOf<Pair<Int, StillAsk>, ArrayDeque<String>>()

  private val loopedAsks: Map<LoopedKey, LoopedAsk> = negotiated.loopedAsks().associateBy { it.key }
  private val looped: Map<LoopedKey, LoopedSource> =
    loopedAsks.mapValues { (key, _) -> checkNotNull(loopedReads[key]) { UNPROVEN_LOOP } }
  private val loopedAudioInput = mutableMapOf<LoopedKey, Int>()

  private val branches = mutableMapOf<String, ArrayDeque<String>>()

  private val movingPads = mutableMapOf<Int, String>()

  private val movingStarts = mutableMapOf<Int, SourceStart>()

  private val heardTracks = mutableMapOf<Int, Int>()

  fun declare() {
    tracks.forEachIndexed { trackIndex, track ->
      val indices = mutableMapOf<Int, Int>()
      track.clips.forEachIndexed { clipIndex, clip ->
        if (skips(trackIndex, clipIndex)) return@forEachIndexed
        val still = clip.stillAsk(negotiated)
        if (still != null) {
          if (track.content != TrackContent.Audio) {
            stillInput.getOrPut(trackIndex to still) {
              inputs.size.also { inputs += stillInputOf(still) }
            }
          }
          return@forEachIndexed
        }
        indices.getOrPut(clip.sourceIndex) {
          val passes = looped[LoopedKey(trackIndex, clip.sourceIndex)]
          inputs.size.also {
            inputs += inputOf(clip, passes?.read)
            passes?.sound?.let { sound ->
              loopedAudioInput[LoopedKey(trackIndex, clip.sourceIndex)] = inputs.size
              inputs += inputOf(clip, sound)
            }
          }
        }
      }
      clipInput += indices
    }
  }

  fun inputOf(
    trackIndex: Int,
    clipIndex: Int,
  ): Int = clipInput[trackIndex].getValue(tracks[trackIndex].clips[clipIndex].sourceIndex)

  fun pad(
    trackIndex: Int,
    index: Int,
    audio: Boolean,
  ): String {
    val clips = tracks[trackIndex].clips
    if (!audio) clips[index].stillAsk(negotiated)?.let { return stillPad(trackIndex, it) }
    val sourceIndex = clips[index].sourceIndex
    val passes = looped[LoopedKey(trackIndex, sourceIndex)]
    val read = if (audio) passes?.sound else passes?.read
    val input =
      if (audio && passes != null) {
        checkNotNull(loopedAudioInput[LoopedKey(trackIndex, sourceIndex)]) { UNPROVEN_SOUND }
      } else {
        clipInput[trackIndex].getValue(sourceIndex)
      }
    val laid = clips.filter { it.sourceIndex == sourceIndex }
    val pad =
      if (audio) {
        val ordinal = checkNotNull(clips[index].audioTrack).ordinal
        heardTracks[input] = ordinal
        "$input:a:$ordinal"
      } else if (clips[index].shutter != null) {
        movingPad(input, laid, read)
      } else {
        "$input:v"
      }
    val count = laid.count { audio || it.pictureSlots(frameRate) > 0 }
    if (count == 1) return pad

    return branches
      .getOrPut(pad) {
        val kind = if (audio) "a" else "v"
        val outlets = List(count) { pass -> "$kind${input}p$pass" }
        if (audio) graph.asplit(pad, outlets) else graph.split(pad, outlets)
        if (read == null) return@getOrPut ArrayDeque(outlets)
        val windows = laid.indices.mapNotNull(read::passWindow)
        ArrayDeque(
          windows.mapIndexed { entry, window ->
            "$kind${input}w$entry".also { graph.chain(listOf(outlets[entry]), window.nodes(), it) }
          },
        )
      }.removeFirst()
  }

  fun settleMotion() {
    inputs.toList().forEachIndexed { index, spec ->
      val feed = (spec.source as? InputSource.Moving)?.feed ?: return@forEachIndexed
      val heard = heardTracks[feed.input] ?: return@forEachIndexed
      val start = movingStarts[feed.input] ?: return@forEachIndexed
      val delay = start.effectiveStart(readsVideo = false, heard) - start.effectiveStart(readsVideo = true, heard)
      inputs[index] = InputSpec(source = InputSource.Moving(feed.hearing(heard)))
      inputs[feed.input] = inputs[feed.input].delayedBy(delay)
    }
  }

  private fun movingPad(
    input: Int,
    runs: List<ResolvedClip>,
    read: LoopedRead?,
  ): String =
    movingPads.getOrPut(input) {
      val laid = runs.filter { it.pictureSlots(frameRate) > 0 }
      val clip = laid.first()
      starts[clip.source]?.takeIf { it.isDiscontinuous }?.let { movingStarts[input] = it }
      val decoded = decodes[clip.source] ?: DecodedFrame()
      val video = clip.info.video
      val toneMap =
        video?.hdrTransfer?.takeIf { negotiated.hdr == ResolvedHdr.ToneMap }?.let { toneMapFragment(it) }
      val format =
        if (toneMap == null) RawFormat.of(decoded.pixelFormat, video?.hasAlpha == true) else RawFormat.TONE_MAPPED
      val passes =
        if (read == null) {
          laid.map { it.motionPass(frameRate) }
        } else {
          runs.mapIndexedNotNull { pass, run ->
            read.passWindow(pass)?.let { run.motionPass(frameRate, it.start, it.shift) }
          }
        }
      val isFullRange = toneMap == null && (decoded.range == FULL_RANGE || format.isFullRange)
      val feed =
        MotionFeed(
          input = input,
          shutter = checkNotNull(clip.shutter),
          format = format,
          matrix = decoded.matrix.takeIf { toneMap == null },
          isFullRange = isFullRange,
          passes = passes,
          end = if (read == null) laid.maxOf { it.readWindow(frameRate).end } else null,
          prepares = toneMap?.chain.orEmpty(),
          sidecars = toneMap?.sidecars.orEmpty(),
          opens = if (read == null) laid.minOf { it.readWindow(frameRate).opens } else null,
          shownFrom = laid.minOf { it.span.start },
          shownUntil = laid.maxOf { it.span.endExclusive ?: Duration.INFINITE },
        )
      val index = inputs.size
      inputs += InputSpec(source = InputSource.Moving(feed))
      val tags = if (toneMap == null) decoded.tags(isFullRange) else listOf(bt709Tags())
      "m$index".also { graph.chain(listOf("$index:v"), motionFeedNodes(tags, index), it) }
    }

  private fun stillPad(
    trackIndex: Int,
    ask: StillAsk,
  ): String {
    val key = trackIndex to ask
    val laid = tracks[trackIndex].clips.filter { it.stillAsk(negotiated) == ask && it.pictureSlots(frameRate) > 0 }
    val input = checkNotNull(stillInput[key]) { UNREAD_STILL }
    return stillPads
      .getOrPut(key) {
        val read = checkNotNull(stills[ask]) { UNREAD_STILL }
        val length = laid.maxOf { it.stillLength(frameRate) }
        val hasAlpha = laid.any { it.info.video?.hasAlpha == true }
        val format = if (hasAlpha) "rgba" else pixelFormat
        val prelude = "s${input}p"
        graph.chain(listOf("$input:v"), stillPrelude(read, frameRate, format, length), prelude)
        if (laid.size == 1) return@getOrPut ArrayDeque(listOf(prelude))
        val outlets = List(laid.size) { "s${input}o$it" }
        graph.split(prelude, outlets)
        ArrayDeque(outlets)
      }.removeFirst()
  }

  private fun stillInputOf(ask: StillAsk): InputSpec {
    val read = checkNotNull(stills[ask]) { UNREAD_STILL }
    return InputSpec(
      source = InputSource.OfImage(read.image),
      loopFrameRate = frameRate,
      repeat = StillRepeat.Graph,
      decoderThreads = decoderThreads,
    )
  }

  private fun inputOf(
    clip: ResolvedClip,
    passes: LoopedRead?,
  ): InputSpec {
    val solid = clip.source as? MediaSource.Solid
    if (solid != null) return InputSpec(source = solidInput(solid, clip, frameRate, negotiated.hdrTransfer))
    val path = checkNotNull(readablePath(clip.source, bytesRoot)) { UNREADABLE_SOURCE }
    val description = clip.source.describe()
    return InputSpec(
      source = passes?.let { InputSource.OfPasses(path, description, it) } ?: InputSource.OfPath(path, description),
      decoderThreads = decoderThreads,
      videoDecoder =
        clip.info.video
          ?.takeIf { it.hasAlpha }
          ?.let { libvpxAlphaDecoder(it.codec.kind) },
    )
  }

  private companion object {
    const val FULL_RANGE = "pc"
    const val UNPROVEN_LOOP = "A looping clip was lowered before its passes were read."
    const val UNREAD_STILL = "A still was lowered before its picture was read."
    const val UNPROVEN_SOUND = "A looping clip's sound was lowered before its passes were read."
  }
}
