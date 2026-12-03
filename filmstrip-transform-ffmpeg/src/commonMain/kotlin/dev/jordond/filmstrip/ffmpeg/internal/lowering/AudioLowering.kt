package dev.jordond.filmstrip.ffmpeg.internal.lowering

import dev.jordond.filmstrip.edit.TrackContent
import dev.jordond.filmstrip.edit.audioFramesOf
import dev.jordond.filmstrip.effect.FilterArgument
import dev.jordond.filmstrip.effect.FilterNode
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedClip
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedComposition
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedTrack
import kotlin.time.Duration

internal class AudioLowering(
  negotiated: ResolvedComposition,
  private val graph: FilterGraphBuilder,
  private val inputs: MutableList<InputSpec>,
  private val branchPad: (trackIndex: Int, clipIndex: Int) -> String,
) {
  private val tracks = negotiated.tracks
  private val format = checkNotNull(negotiated.output.audioFormat) { "AudioLowering needs an audio format" }
  private val mixEffects = negotiated.mixAudioEffects.flatMap { it.effect.newFilters(format) }
  private val duration = negotiated.duration

  fun build(): String {
    val contributing =
      tracks.withIndex().filter { (_, track) ->
        track.content != TrackContent.Video && track.clips.isNotEmpty()
      }
    if (contributing.isEmpty()) return silence()

    val trackLabels = contributing.map { (trackIndex, track) -> trackLabel(trackIndex, track) }
    val mixed = if (trackLabels.size == 1) trackLabels.single() else mix(trackLabels)
    return finish(mixed)
  }

  private fun trackLabel(
    trackIndex: Int,
    track: ResolvedTrack,
  ): String {
    val segments =
      track.clips.mapIndexed { clipIndex, clip ->
        val label = "a${trackIndex}c$clipIndex"
        graph.chain(
          listOf(audioPad(clip, trackIndex, clipIndex)),
          audioNodes(clip),
          label,
        )
        label
      }

    var label =
      if (segments.size == 1) {
        segments.single()
      } else {
        "at$trackIndex".also {
          graph.chain(
            segments,
            listOf(FilterNode("concat", "n" to segments.size.toString(), "v" to "0", "a" to "1")),
            it,
          )
        }
      }

    if (track.start > Duration.ZERO) {
      val delayed = "ad$trackIndex"
      graph.chain(
        listOf(label),
        listOf(FilterNode("adelay", "delays" to track.start.inWholeMilliseconds.toString(), "all" to "1")),
        delayed,
      )
      label = delayed
    }
    return label
  }

  private fun mix(trackLabels: List<String>): String =
    "amixed".also { label ->
      graph.chain(
        trackLabels,
        listOf(
          FilterNode(
            "amix",
            "inputs" to trackLabels.size.toString(),
            "duration" to "longest",
            "dropout_transition" to "0",
            "normalize" to "0",
          ),
        ),
        label,
      )
    }

  private fun finish(mixed: String): String {
    val out = "aout"
    graph.chain(
      listOf(mixed),
      listOf(
        atrimTo(duration),
        ASETPTS,
        FilterNode("aresample", "async" to "1", "first_pts" to "0"),
        aformat(),
      ) + pinned(mixEffects, Duration.ZERO, duration),
      out,
    )
    return out
  }

  private fun pinned(
    effects: List<FilterNode>,
    opens: Duration,
    length: Duration,
  ): List<FilterNode> {
    if (effects.isEmpty()) return emptyList()
    val samples = audioFramesOf(length, format.sampleRate).toString()
    val onTimeline =
      if (opens > Duration.ZERO) {
        listOf(FilterNode("asetpts", "expr" to "PTS-STARTPTS+${formatSeconds(opens.seconds())}/TB"))
      } else {
        emptyList()
      }
    return onTimeline + effects +
      listOf(
        aformat(),
        FilterNode("apad", "whole_len" to samples),
        FilterNode("atrim", "end_sample" to samples),
        ASETPTS,
      )
  }

  private fun audioPad(
    clip: ResolvedClip,
    trackIndex: Int,
    clipIndex: Int,
  ): String {
    if (clip.hasAudio) return branchPad(trackIndex, clipIndex)
    val generated = inputs.size
    inputs +=
      InputSpec(
        source = InputSource.Generated("anullsrc=r=${format.sampleRate}:cl=stereo"),
        durationSeconds = clip.outputDuration.seconds(),
      )
    return "$generated:a"
  }

  private fun audioNodes(clip: ResolvedClip): List<FilterNode> =
    buildList {
      if (clip.hasAudio) {
        add(
          FilterNode(
            "atrim",
            "start" to formatSeconds(clip.start.seconds()),
            "end" to formatSeconds(clip.end.seconds()),
          ),
        )
      }
      add(ASETPTS)
      add(aformat())
      if (clip.hasAudio && clip.speed.constantFactor != 1.0) addAll(stretchedNodes(clip))
      addAll(pinned(clip.audioEffects.flatMap { it.effect.newFilters(format) }, clip.span.start, clip.outputDuration))
      val constant = clip.gain.constant
      if (constant != null) {
        if (constant != 1f) add(FilterNode("volume", "volume" to constant.toString()))
      } else {
        add(FilterNode("asetnsamples", "n" to RAMP_FRAME_SAMPLES.toString(), "p" to "0"))
        volumeExpressions(clip.gain).forEach { add(FilterNode("volume", "volume" to it, "eval" to "frame")) }
      }
    }

  private fun stretchedNodes(clip: ResolvedClip): List<FilterNode> {
    val samples = audioFramesOf(clip.outputDuration, format.sampleRate).toString()
    val filler = FilterNode("apad", "pad_dur" to formatSeconds(ATEMPO_FILLER_SECONDS * maxOf(clip.steadyFactor, 1.0)))
    return listOf(filler) + atempoStagesFor(clip.steadyFactor).map { FilterNode("atempo", "tempo" to it.toString()) } +
      listOf(
        FilterNode("apad", "whole_len" to samples),
        FilterNode("atrim", "end_sample" to samples),
        ASETPTS,
      )
  }

  private fun silence(): String {
    val index = inputs.size
    inputs +=
      InputSpec(
        source = InputSource.Generated("anullsrc=r=${format.sampleRate}:cl=stereo"),
        durationSeconds = duration.seconds(),
      )
    return "aout".also {
      graph.chain(listOf("$index:a"), listOf(ASETPTS, aformat()) + pinned(mixEffects, Duration.ZERO, duration), it)
    }
  }

  private fun atrimTo(end: Duration): FilterNode = FilterNode("atrim", "end" to formatSeconds(end.seconds()))

  private fun aformat(): FilterNode =
    FilterNode(
      "aformat",
      listOf(
        FilterArgument("sample_fmts", "fltp"),
        FilterArgument("sample_rates", format.sampleRate.toString()),
        FilterArgument("channel_layouts", if (format.channelCount == 1) "mono" else "stereo"),
      ),
    )

  private companion object {
    val ASETPTS = FilterNode("asetpts", "expr" to "PTS-STARTPTS")
  }
}

internal val ResolvedClip.hasAudio: Boolean get() = audioTrack != null

internal fun atempoStagesFor(speed: Double): List<Double> =
  buildList {
    var left = speed
    while (left < ATEMPO_MIN) {
      add(ATEMPO_MIN)
      left /= ATEMPO_MIN
    }
    add(left)
  }

private const val ATEMPO_MIN = 0.5

private const val ATEMPO_FILLER_SECONDS = 0.12

private const val RAMP_FRAME_SAMPLES = 64
