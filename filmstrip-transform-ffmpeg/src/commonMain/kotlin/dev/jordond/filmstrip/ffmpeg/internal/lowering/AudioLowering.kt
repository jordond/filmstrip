package dev.jordond.filmstrip.ffmpeg.internal.lowering

import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.edit.TrackContent
import dev.jordond.filmstrip.edit.audioFramesOf
import dev.jordond.filmstrip.edit.outputLengthOf
import dev.jordond.filmstrip.effect.FilterArgument
import dev.jordond.filmstrip.effect.FilterNode
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedClip
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedComposition
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedTrack
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

internal class AudioLowering(
  negotiated: ResolvedComposition,
  private val graph: FilterGraphBuilder,
  private val inputs: MutableList<InputSpec>,
  private val window: AudioWindow = AudioWindow.NONE,
  private val branchPad: (trackIndex: Int, clipIndex: Int) -> String,
) {
  private val tracks = negotiated.tracks
  private val format = checkNotNull(negotiated.output.audioFormat) { "AudioLowering needs an audio format" }
  private val mixEffects = negotiated.mixAudioEffects.flatMap { it.effect.newFilters(format) }
  private val duration = negotiated.duration
  private val remaining = (duration - window.start).coerceAtLeast(Duration.ZERO)

  fun build(): String {
    val contributing =
      tracks.withIndex().filter { (_, track) ->
        track.content != TrackContent.Video && track.clips.isNotEmpty()
      }
    if (contributing.isEmpty()) return silence()

    val trackLabels =
      contributing.map { (trackIndex, track) -> fromWindow(trackLabel(trackIndex, track), track) }
    val mixed = if (trackLabels.size == 1) trackLabels.single() else mix(trackLabels)
    return finish(mixed)
  }

  private fun opensOf(clip: ResolvedClip): Duration = window.openings[clip]?.opened ?: Duration.ZERO

  private fun sourceOffsetOf(clip: ResolvedClip): Duration = window.openings[clip]?.openedSource ?: Duration.ZERO

  private fun ResolvedClip.sounds(): Boolean = hasAudio && window.dropped.none { it === this }

  private fun fromWindow(
    label: String,
    track: ResolvedTrack,
  ): String {
    val skipped = window.start
    if (skipped <= Duration.ZERO) return label
    return "${label}w".also {
      graph.chain(
        listOf(label),
        listOf(FilterNode("atrim", "start_sample" to audioFramesOf(skipped, format.sampleRate).toString()), ASETPTS),
        it,
      )
    }
  }

  private fun trackLabel(
    trackIndex: Int,
    track: ResolvedTrack,
  ): String {
    val overlaps = track.clips.zipWithNext().any { (outgoing, incoming) -> incoming.span.start < outgoing.span.end() }
    val positions = SamplePositions(track)
    val segments =
      track.clips.mapIndexed { clipIndex, clip ->
        val label = "a${trackIndex}c$clipIndex"
        val pad = audioPad(clip, trackIndex, clipIndex)
        if (clip.sounds() && clip.speed.constantFactor == null) {
          graph.chain(listOf(pad), sourceNodes(clip), "${label}r")
          graph.chain(
            listOf(steppedStretch(clip, "${label}r")),
            exactly(clip.outputDuration - opensOf(clip)) + effectNodes(clip) + frontPad(clip) +
              if (overlaps) exactly(positions.length(clipIndex)) else emptyList(),
            label,
          )
        } else {
          graph.chain(
            listOf(pad),
            audioNodes(clip) + frontPad(clip) + if (overlaps) exactly(positions.length(clipIndex)) else emptyList(),
            label,
          )
        }
        label
      }

    var label =
      when {
        segments.size == 1 -> segments.single()
        overlaps -> overlapped(trackIndex, segments, positions)
        else -> joined(segments, "at$trackIndex")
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

  private fun joined(
    segments: List<String>,
    label: String,
  ): String =
    label.also {
      graph.chain(
        segments,
        listOf(FilterNode("concat", "n" to segments.size.toString(), "v" to "0", "a" to "1")),
        it,
      )
    }

  private fun overlapped(
    trackIndex: Int,
    segments: List<String>,
    positions: SamplePositions,
  ): String {
    val parts = segments.mapIndexed { index, label -> cutParts(label, positions.parts(index), positions.start(index)) }
    val ordered = mutableListOf<String>()
    segments.indices.forEach { index ->
      parts[index][IN_PART]?.let { incoming ->
        val outgoing = checkNotNull(parts[index - 1][OUT_PART]) { "An overlap needs the outgoing clip's tail." }
        ordered += "a${trackIndex}x$index".also { crossfaded(outgoing, incoming, it) }
      }
      parts[index][MID_PART]?.let { ordered += it }
    }
    return if (ordered.size == 1) ordered.single() else joined(ordered, "at$trackIndex")
  }

  private fun cutParts(
    label: String,
    parts: List<LongRange>,
    origin: Long,
  ): Map<Int, String> {
    val kept = parts.withIndex().filter { !it.value.isEmpty() }
    val names = kept.associate { (part, _) -> part to "${label}p$part" }
    if (kept.size == 1) {
      graph.chain(listOf(label), listOf(ASETPTS), names.values.single())
      return names
    }
    if (kept.isEmpty()) return names
    graph.asplit(label, names.values.map { "${it}i" })
    kept.forEach { (part, range) ->
      graph.chain(
        listOf("${names.getValue(part)}i"),
        listOf(
          FilterNode(
            "atrim",
            "start_sample" to (range.first - origin).toString(),
            "end_sample" to (range.last + 1 - origin).toString(),
          ),
          ASETPTS,
        ),
        names.getValue(part),
      )
    }
    return names
  }

  private fun crossfaded(
    outgoing: String,
    incoming: String,
    label: String,
  ) {
    graph.chain(
      listOf(outgoing, incoming),
      listOf(
        FilterNode(
          "amix",
          "inputs" to "2",
          "duration" to "longest",
          "dropout_transition" to "0",
          "normalize" to "0",
        ),
      ),
      label,
    )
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
        atrimTo(remaining),
        ASETPTS,
        FilterNode("aresample", "async" to "1", "first_pts" to "0"),
        aformat(),
      ) + pinned(mixEffects, window.start, remaining),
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
    if (clip.sounds()) return branchPad(trackIndex, clipIndex)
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
      addAll(sourceNodes(clip))
      val factor = clip.speed.constantFactor
      if (clip.sounds() && factor != null && factor != 1.0) addAll(steadyStretch(clip, factor, opensOf(clip)))
      addAll(effectNodes(clip))
    }

  private fun opensClock(opens: Duration): String? =
    if (opens > Duration.ZERO) "${audioFramesOf(opens, format.sampleRate)}/${format.sampleRate}" else null

  private fun frontPad(clip: ResolvedClip): List<FilterNode> {
    val opens = opensOf(clip)
    if (opens <= Duration.ZERO || !clip.sounds()) return emptyList()
    val samples = audioFramesOf(opens, format.sampleRate)
    return listOf(
      FilterNode("asetpts", "expr" to "PTS-STARTPTS+$samples/SR/TB"),
      FilterNode("aresample", "async" to "1", "first_pts" to "0"),
    )
  }

  private fun sourceNodes(clip: ResolvedClip): List<FilterNode> =
    buildList {
      if (clip.sounds()) {
        add(
          FilterNode(
            "atrim",
            "start" to formatSeconds((clip.start + sourceOffsetOf(clip)).seconds()),
            "end" to formatSeconds(clip.end.seconds()),
          ),
        )
      }
      add(ASETPTS)
      add(aformat())
    }

  private fun effectNodes(clip: ResolvedClip): List<FilterNode> =
    buildList {
      val opens = opensOf(clip)
      addAll(
        pinned(
          clip.audioEffects.flatMap { it.effect.newFilters(format) },
          clip.span.start + opens,
          clip.outputDuration - opens,
        ),
      )
      val constant = clip.gain.constant
      if (constant != null) {
        if (constant != 1f) add(FilterNode("volume", "volume" to constant.toString()))
      } else {
        add(FilterNode("asetnsamples", "n" to RAMP_FRAME_SAMPLES.toString(), "p" to "0"))
        volumeExpressions(clip.gain, opensClock(opens)).forEach {
          add(
            FilterNode(
              "volume",
              "volume" to it,
              "eval" to "frame",
            ),
          )
        }
      }
    }

  private fun steadyStretch(
    clip: ResolvedClip,
    factor: Double,
    opens: Duration,
  ): List<FilterNode> = tempoStage(factor) + exactly(clip.outputDuration - opens)

  private fun steppedStretch(
    clip: ResolvedClip,
    input: String,
  ): String {
    val opened = opensOf(clip)
    val skipped = sourceOffsetOf(clip)
    val steps = if (skipped > Duration.ZERO) clip.speed.steps.filter { it.sourceTo > skipped } else clip.speed.steps
    val sourceLength = clip.end - clip.start - skipped
    val chunks = steps.indices.map { "${input}s$it" }
    graph.asplit(input, steps.indices.map { "${input}i$it" })
    steps.forEachIndexed { index, step ->
      val before = if (index > 0) ATEMPO_STEP_CROSSFADE / 2 else Duration.ZERO
      val after = if (index < steps.lastIndex) ATEMPO_STEP_CROSSFADE / 2 else Duration.ZERO
      val from = maxOf(step.sourceFrom, skipped) - skipped
      val readFrom = (from - (ATEMPO_STEP_PREROLL + before) * step.factor).coerceAtLeast(Duration.ZERO)
      val readTo = minOf(sourceLength, step.sourceTo - skipped + (ATEMPO_STEP_PREROLL + after) * step.factor)
      val opens = outputLengthOf(from - readFrom, step.factor) - before
      val length = step.outputTo - maxOf(step.outputFrom, opened)
      graph.chain(
        listOf("${input}i$index"),
        listOf(
          FilterNode("atrim", "start" to formatSeconds(readFrom.seconds()), "end" to formatSeconds(readTo.seconds())),
          ASETPTS,
        ) + tempoStage(step.factor) +
          listOf(
            FilterNode(
              "atrim",
              "start" to formatSeconds(opens.seconds()),
              "end" to formatSeconds((opens + before + length + after).seconds()),
            ),
            ASETPTS,
          ),
        chunks[index],
      )
    }
    return chunks.drop(1).foldIndexed(chunks.first()) { index, joined, chunk ->
      "${input}x$index".also {
        graph.chain(
          listOf(joined, chunk),
          listOf(FilterNode("acrossfade", "d" to formatSeconds(ATEMPO_STEP_CROSSFADE.seconds()))),
          it,
        )
      }
    }
  }

  private fun filler(factor: Double): FilterNode =
    FilterNode("apad", "pad_dur" to formatSeconds(ATEMPO_FILLER_SECONDS * maxOf(factor, 1.0)))

  private fun tempoStage(factor: Double): List<FilterNode> =
    listOf(FFMPEG_ATEMPO_FIRST_FRAME, filler(factor)) + atempoNodes(factor)

  private fun atempoNodes(factor: Double): List<FilterNode> =
    atempoStagesFor(factor).map { FilterNode("atempo", "tempo" to it.toString()) }

  private fun exactly(length: Long): List<FilterNode> {
    val samples = length.toString()
    return listOf(
      FilterNode("apad", "whole_len" to samples),
      FilterNode("atrim", "end_sample" to samples),
      ASETPTS,
    )
  }

  private fun exactly(length: Duration): List<FilterNode> = exactly(audioFramesOf(length, format.sampleRate))

  private fun silence(): String {
    val index = inputs.size
    inputs +=
      InputSpec(
        source = InputSource.Generated("anullsrc=r=${format.sampleRate}:cl=stereo"),
        durationSeconds = remaining.seconds(),
      )
    return "aout".also {
      graph.chain(listOf("$index:a"), listOf(ASETPTS, aformat()) + pinned(mixEffects, window.start, remaining), it)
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

  private inner class SamplePositions(
    private val track: ResolvedTrack,
  ) {
    private val origin =
      track.clips
        .first()
        .span.start

    fun start(index: Int): Long = audioFramesOf(track.clips[index].span.start - origin, format.sampleRate)

    fun end(index: Int): Long = audioFramesOf(track.clips[index].span.end() - origin, format.sampleRate)

    fun length(index: Int): Long = end(index) - start(index)

    fun parts(index: Int): List<LongRange> {
      val start = start(index)
      val end = end(index)
      val opens = if (index > 0) maxOf(start, end(index - 1)) else start
      val closes = if (index < track.clips.lastIndex) minOf(end, start(index + 1)) else end
      return listOf(start until opens, opens until closes, closes until end)
    }
  }

  private companion object {
    val ASETPTS = FilterNode("asetpts", "expr" to "PTS-STARTPTS")
    val FFMPEG_ATEMPO_FIRST_FRAME = FilterNode("asetnsamples", "n" to "1024", "p" to "0")
    const val IN_PART = 0
    const val MID_PART = 1
    const val OUT_PART = 2
  }
}

private fun TimeRange.end(): Duration = checkNotNull(endExclusive) { "A laid clip's span has no end." }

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

internal const val RAMP_FRAME_SAMPLES = 64

internal val ATEMPO_STEP_PREROLL: Duration = 100.milliseconds

internal val ATEMPO_STEP_CROSSFADE: Duration = 10.milliseconds
