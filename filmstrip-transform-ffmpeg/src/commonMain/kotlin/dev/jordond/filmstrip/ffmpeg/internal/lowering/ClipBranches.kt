package dev.jordond.filmstrip.ffmpeg.internal.lowering

import dev.jordond.filmstrip.edit.TrackContent
import dev.jordond.filmstrip.effect.StillRepeat
import dev.jordond.filmstrip.ffmpeg.internal.probe.libvpxAlphaDecoder
import dev.jordond.filmstrip.ffmpeg.internal.process.BytesRoot
import dev.jordond.filmstrip.ffmpeg.internal.process.readablePath
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.media.describe
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedClip
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedComposition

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
    val pad = if (audio) "$input:a:${checkNotNull(clips[index].audioTrack).ordinal}" else "$input:v"
    val laid = clips.filter { it.sourceIndex == sourceIndex }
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
    const val UNPROVEN_LOOP = "A looping clip was lowered before its passes were read."
    const val UNREAD_STILL = "A still was lowered before its picture was read."
    const val UNPROVEN_SOUND = "A looping clip's sound was lowered before its passes were read."
  }
}
