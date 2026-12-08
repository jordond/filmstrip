package dev.jordond.filmstrip.ffmpeg.internal.lowering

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
  loopedReads: Map<Int, LoopedSource>,
  private val decoderThreads: Int?,
) {
  private val tracks = negotiated.tracks
  private val frameRate = negotiated.output.frameRate

  private val clipInput = mutableListOf<Map<Int, Int>>()

  private val loopedAsks: Map<Int, LoopedAsk> = negotiated.loopedAsks().associateBy { it.sourceIndex }
  private val looped: Map<Int, LoopedSource> =
    loopedAsks.mapValues { (sourceIndex, _) -> checkNotNull(loopedReads[sourceIndex]) { UNPROVEN_LOOP } }
  private val loopedAudioInput = mutableMapOf<Int, Int>()

  private val branches = mutableMapOf<String, ArrayDeque<String>>()

  fun declare() {
    tracks.forEachIndexed { trackIndex, track ->
      val indices = mutableMapOf<Int, Int>()
      track.clips.forEach { clip ->
        indices.getOrPut(clip.sourceIndex) {
          val passes = looped[clip.sourceIndex].takeIf { trackIndex == 0 }
          inputs.size.also {
            inputs += inputOf(clip, passes?.read)
            passes?.sound?.let { sound ->
              loopedAudioInput[clip.sourceIndex] = inputs.size
              inputs += inputOf(clip, sound)
            }
          }
        }
      }
      clipInput += indices
    }
  }

  fun pad(
    trackIndex: Int,
    index: Int,
    audio: Boolean,
  ): String {
    val clips = tracks[trackIndex].clips
    val sourceIndex = clips[index].sourceIndex
    val passes = looped[sourceIndex].takeIf { trackIndex == 0 }
    val read = if (audio) passes?.sound else passes?.read
    val input =
      if (audio && passes != null) {
        checkNotNull(loopedAudioInput[sourceIndex]) { UNPROVEN_SOUND }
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
    const val UNPROVEN_SOUND = "A looping clip's sound was lowered before its passes were read."
  }
}
