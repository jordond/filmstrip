package dev.jordond.filmstrip.ffmpeg.internal.lowering

import dev.jordond.filmstrip.ffmpeg.internal.process.BytesRoot
import dev.jordond.filmstrip.ffmpeg.internal.process.readablePath
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.media.describe
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedClip
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedComposition
import kotlin.time.Duration

/**
 * How many threads a clip's decoder runs on when the plan runs a look.
 */
internal const val LOOK_DECODER_THREADS: Int = 1

/**
 * Opens the inputs a plan's clips read and hands each laid clip the pad it reads its own branch from.
 *
 * @param inputs The plan's inputs, which [declare] adds the clips' to.
 * @param loopedReads The list each clip [loopedAsks] names reads its picture off, by the clip's source index.
 * @param decoderThreads How many threads each file clip's decoder runs on, or null for ffmpeg's own count.
 */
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

  // The input each track's clips are opened through, by track and then by
  // ResolvedClip.sourceIndex, so every pass of one clip reads the same input.
  private val clipInput = mutableListOf<Map<Int, Int>>()

  // The primary's clips whose picture is read off a list, by source index, and the plain input each of them reads
  // its sound from.
  private val loopedAsks: Map<Int, LoopedAsk> = negotiated.loopedAsks().associateBy { it.sourceIndex }
  private val looped: Map<Int, LoopedSource> =
    loopedAsks.mapValues { (sourceIndex, _) -> checkNotNull(loopedReads[sourceIndex]) { UNPROVEN_LOOP } }
  private val loopedAudioInput = mutableMapOf<Int, Int>()

  // The pads waiting to be handed out for an input whose branch was split, keyed by the pad the
  // split reads. Filled the first time a pass asks for a branch of a clip the plan laid more than
  // once, and drained in the order the passes are lowered.
  private val branches = mutableMapOf<String, ArrayDeque<String>>()

  /**
   * Opens one input per clip the caller wrote, not per pass the plan laid.
   *
   * A looping track names the same clip once for every pass, and an input per pass would open a decoder for each,
   * whose frames add up with every pass laid. A file clip's picture is read off a list naming the file once a pass,
   * so the split its passes read from holds only the frames of the pass being drawn. Its sound is read off a plain
   * input of the same file, and that split holds one pass of samples, as does the split a solid's passes read, whose
   * frames are one shared picture.
   */
  fun declare() {
    tracks.forEachIndexed { trackIndex, track ->
      val indices = mutableMapOf<Int, Int>()
      track.clips.forEach { clip ->
        indices.getOrPut(clip.sourceIndex) {
          val passes = looped[clip.sourceIndex].takeIf { trackIndex == 0 }
          inputs.size.also {
            inputs += inputOf(clip, passes?.read)
            if (passes != null && loopedAsks.getValue(clip.sourceIndex).audioOrdinal != null) {
              loopedAudioInput[clip.sourceIndex] = inputs.size
              inputs += inputOf(clip, passes = null)
            }
          }
        }
      }
      clipInput += indices
    }
  }

  /**
   * The pad the [index]th laid clip of [trackIndex] reads its own branch from.
   *
   * A pad may be read only once, so a clip the plan laid more than once cannot have every pass read
   * its input directly. The first pass to ask splits the branch into one pad per pass, and the rest
   * take theirs from what that left. A picture read off a list is cut to the pass's own window of it
   * on the way, and a sound that sits later on its own input than beside the picture is moved back first.
   */
  fun pad(
    trackIndex: Int,
    index: Int,
    audio: Boolean,
  ): String {
    val clips = tracks[trackIndex].clips
    val sourceIndex = clips[index].sourceIndex
    val passes = looped[sourceIndex].takeIf { trackIndex == 0 }
    val input =
      loopedAudioInput[sourceIndex].takeIf { audio && passes != null } ?: clipInput[trackIndex].getValue(sourceIndex)
    // The planner settled which audio track the clip plays, and ffprobe lists a source's audio tracks in the order
    // ffmpeg numbers its audio streams, so the track's ordinal is the stream to read.
    val pad = if (audio) "$input:a:${checkNotNull(clips[index].audioTrack).ordinal}" else "$input:v"
    // A pass that lays no picture reads no video branch, and a split outlet nothing reads is a graph
    // ffmpeg refuses to run.
    val laid = clips.filter { it.sourceIndex == sourceIndex }
    val count = laid.count { audio || it.pictureSlots(frameRate) > 0 }
    if (count == 1) return pad

    return branches
      .getOrPut(pad) {
        val outlets = List(count) { pass -> "${if (audio) "a" else "v"}${input}p$pass" }
        when {
          !audio -> graph.split(pad, outlets)
          passes == null || passes.audioShift == Duration.ZERO -> graph.asplit(pad, outlets)
          else -> graph.asplit("a${input}s".also { graph.chain(listOf(pad), listOf(passes.audioNode()), it) }, outlets)
        }
        if (audio || passes == null) return@getOrPut ArrayDeque(outlets)
        val windows = laid.indices.mapNotNull(passes.read::passWindow)
        ArrayDeque(
          windows.mapIndexed { entry, window ->
            "v${input}w$entry".also { graph.chain(listOf(outlets[entry]), window.nodes(), it) }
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
    )
  }

  private companion object {
    const val UNPROVEN_LOOP = "A looping clip was lowered before its passes were read."
  }
}
