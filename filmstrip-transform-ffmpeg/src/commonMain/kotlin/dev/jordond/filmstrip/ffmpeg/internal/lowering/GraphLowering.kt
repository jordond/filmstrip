package dev.jordond.filmstrip.ffmpeg.internal.lowering

import dev.jordond.filmstrip.edit.AudioSpec
import dev.jordond.filmstrip.edit.outputSlotOf
import dev.jordond.filmstrip.effect.AuxInput
import dev.jordond.filmstrip.effect.FilterFragment
import dev.jordond.filmstrip.effect.FilterNode
import dev.jordond.filmstrip.effect.LiveInput
import dev.jordond.filmstrip.effect.Sidecar
import dev.jordond.filmstrip.effect.WINDOW_CLOCK
import dev.jordond.filmstrip.export.ExportPath
import dev.jordond.filmstrip.ffmpeg.internal.probe.SourceStart
import dev.jordond.filmstrip.ffmpeg.internal.process.BytesRoot
import dev.jordond.filmstrip.ffmpeg.internal.process.DEFAULT_BYTES_ROOT
import dev.jordond.filmstrip.geometry.Fill
import dev.jordond.filmstrip.internal.periodText
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.transform.internal.geometry.showsBlurredFill
import dev.jordond.filmstrip.transform.internal.heldTail
import dev.jordond.filmstrip.transform.internal.negotiation.takesSquarePixels
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedClip
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedComposition
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedEffect
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedHdr
import dev.jordond.filmstrip.transform.internal.resolve.TransitionPartner
import dev.jordond.filmstrip.transform.internal.resolve.anyClipHasAlpha
import dev.jordond.filmstrip.transform.internal.resolve.effectsOverFill
import dev.jordond.filmstrip.transform.internal.resolve.effectsUnderFill
import dev.jordond.filmstrip.transform.internal.resolve.paintsFillAfterEffects
import dev.jordond.filmstrip.transform.internal.videoSlots
import kotlin.time.Duration

internal class GraphLowering(
  private val negotiated: ResolvedComposition,
  hdrPixelFormat: String?,
  private val bytesRoot: BytesRoot = DEFAULT_BYTES_ROOT,
  private val sdColors: Map<MediaSource, SdColor> = emptyMap(),
  private val keepsSdColor: Boolean = true,
  private val tailFormatSources: Set<MediaSource> = emptySet(),
  private val untaggedSources: Set<MediaSource> = emptySet(),
  private val readsLivePlanes: Boolean = false,
  private val liveForm: Invocation? = null,
  private val liveFallback: String? = null,
  private val copyVideoPackets: Int? = null,
  private val loopedReads: Map<LoopedKey, LoopedSource> = emptyMap(),
  private val stills: Map<StillAsk, ReadStill> = emptyMap(),
  private val previewAt: Duration = Duration.ZERO,
  decodes: Map<MediaSource, DecodedFrame> = emptyMap(),
  starts: Map<MediaSource, SourceStart> = emptyMap(),
) {
  private val tracks = negotiated.tracks
  private val output = negotiated.output
  private val duration = negotiated.duration
  private val frameRate = output.frameRate

  private val inputs = mutableListOf<InputSpec>()

  private val graph = FilterGraphBuilder()

  private val sidecars = mutableListOf<Sidecar>()

  private val pixelFormat: String = writtenPixelFormat(hdrPixelFormat)

  private val laidColor = LaidColor(negotiated, sdColors, keepsSdColor)

  private val runsLook: Boolean =
    (tracks.flatMap { track -> track.clips.flatMap { it.effects } } + negotiated.compositionEffects)
      .any { it.effect.fragment.laysBranches }

  private val renderedHeldTail: LongRange =
    if (negotiated.audio == AudioSpec.AudioOnly) LongRange.EMPTY else negotiated.heldTail

  private val windowOpening: Duration by lazy { windowSeek(true, frameRate, renderedHeldTail, previewAt) }

  private val primaryWindow: PrimaryWindow? by lazy { negotiated.primaryWindow(frameRate, windowOpening, ::slotsOf) }

  private val clipBranches =
    ClipBranches(
      negotiated,
      graph,
      inputs,
      bytesRoot,
      loopedReads,
      if (runsLook) LOOK_DECODER_THREADS else null,
      stills,
      pixelFormat,
      decodes,
      starts,
    ) { trackIndex, clipIndex -> trackIndex == 0 && primaryWindow?.dropped(clipIndex) == true }

  private val layers =
    LayerLowering(
      graph,
      negotiated,
      pixelFormat,
      clipOf = { trackIndex, index, slots ->
        val clip = tracks[trackIndex].clips[index]
        buildClip(clip, index, clipBranches.pad(trackIndex, index, audio = false), slots, trackIndex)
      },
      underFill = { read, lane ->
        compositionEffects(effectsUnderFill, read, firstIndex = 0, lane = lane, format = layerPixelFormat(pixelFormat))
      },
      colourEdges = { read, trackIndex -> mixColourEdges(read, trackIndex) },
      sidecars = sidecars,
    )

  private val windowedClip: ResolvedClip? =
    tracks
      .firstOrNull()
      ?.takeIf { it.start == Duration.ZERO && it.clips.size == 1 && tracks.none { track -> track.layer != null } }
      ?.clips
      ?.first()
      ?.takeIf { it.source !is MediaSource.Image }
  private val seekBase: Duration? = windowedClip?.start

  private val effectsUnderFill = negotiated.effectsUnderFill
  private val effectsOverFill = negotiated.effectsOverFill

  private val deferFill: Boolean =
    negotiated.paintsFillAfterEffects &&
      (
        effectsUnderFill.isNotEmpty() || negotiated.hdrTransfer != null || negotiated.buildsCanvas ||
          negotiated.anyClipHasAlpha
      )

  private val tailPixelFormat: String = if (deferFill) alphaPixelFormat(pixelFormat) else pixelFormat

  private val padColor: String = if (deferFill) transparentColor() else fillColor(negotiated.fill)

  private val hoistedLook: FilterFragment? by lazy {
    hoistableLook(tracks.firstOrNull(), output.size, tailFormatSources, plainTail = plainTail(), ::slotsOf)
  }

  private fun plainTail(): Boolean =
    negotiated.hdr != ResolvedHdr.ToneMap && negotiated.hdrTransfer == null && !deferFill && !laidColor.convertsLaid

  fun build(): Invocation {
    if (negotiated.path ==
      ExportPath.Copy
    ) {
      return negotiated.copyInvocation(seekBase, sdColors, bytesRoot, copyVideoPackets)
    }

    clipBranches.declare()

    val videoLabel = if (negotiated.audio == AudioSpec.AudioOnly) null else buildVideo()
    val audioLabel =
      if (output.audioFormat == null) {
        null
      } else {
        AudioLowering(negotiated, graph, inputs, audioWindow()) { track, clip ->
          clipBranches.pad(track, clip, audio = true)
        }.build()
      }
    clipBranches.settleMotion()

    return Invocation(
      inputs = inputs,
      filterGraph = graph.build(*listOfNotNull(videoLabel, audioLabel).toTypedArray()),
      videoLabel = videoLabel,
      audioLabel = audioLabel,
      output = output,
      videoEncoder = negotiated.encoderName,
      duration = duration,
      hdrTransfer = negotiated.hdrTransfer,
      previewColor = laidColor.kept?.toBt709Nodes(output.size).orEmpty(),
      seeks = seeks(),
      videoSlots = videoLabel?.let { negotiated.videoSlots },
      heldTail = renderedHeldTail,
      sidecars = sidecars.distinct(),
      liveForm = liveForm,
      liveFallback = liveFallback,
    )
  }

  private fun seeks(): List<InputSeek> {
    primaryWindow?.let { window ->
      return window.windowedIndices.map { index ->
        val clip = tracks.first().clips[index]
        InputSeek(
          clipBranches.inputOf(0, index),
          clip.start,
          clip.speed,
          window.clipStart(index),
          clip.retimes(frameRate),
        )
      }
    }
    val clip = windowedClip ?: return emptyList()
    return listOfNotNull(seekBase?.let { InputSeek(0, it, clip.speed, Duration.ZERO, clip.retimes(frameRate)) })
  }

  private fun audioWindow(): AudioWindow {
    if (previewAt <= Duration.ZERO) return AudioWindow.NONE
    val start = windowLanding(true, frameRate, previewAt)
    val opened = windowOpening
    val window = primaryWindow
    if (window != null) {
      val primary = tracks.first().clips
      val openings =
        window.windowedIndices
          .filter { primary[it].hasAudio }
          .associate { index ->
            val into = opened - window.clipStart(index)
            primary[index] to ClipOpening(into, primary[index].speed.sourceOffsetAt(into))
          }
      val dropped = primary.filterIndexed { index, _ -> window.dropped(index) }
      return AudioWindow(start, openings, dropped)
    }
    val clip = windowedClip?.takeIf { it.hasAudio } ?: return AudioWindow(start)
    return AudioWindow(start, mapOf(clip to ClipOpening(opened, clip.speed.sourceOffsetAt(opened))))
  }

  private fun buildVideo(): String {
    val primary = tracks.first()
    val window = primaryWindow
    val dissolve = DissolveLane(graph, frameRate, output.size, pixelFormat, lightMix(), window?.slot ?: 0L)
    val segments =
      primary.clips.mapIndexedNotNull { index, clip ->
        if (window?.dropped(index) == true) return@mapIndexedNotNull null
        val skipped = window?.skipped(index) ?: 0L
        (slotsOf(clip) - skipped).takeIf { it > 0 }?.let { slots ->
          val whole = buildClip(clip, index, clipBranches.pad(0, index, audio = false), slots, window = window)
          dissolve.splitHead(whole, index, clip, slots, skipped)
        }
      }
    check(segments.isNotEmpty()) { "The primary covers no output slot, which the planner refuses before it lowers." }

    var current =
      if (segments.size == 1) {
        segments.single()
      } else {
        "vcat".also { label ->
          val concat = FilterNode("concat", "n" to segments.size.toString(), "v" to "1", "a" to "0")
          graph.chain(
            segments,
            listOf(concat, FilterNode("copy"), FilterNode("settb", "expr" to frameRate.periodText)),
            label,
          )
        }
      }

    hoistedLook?.let { look ->
      sidecars += look.sidecars
      current = "vhoist".also { graph.branches(current, look, it, Duration.ZERO, liveChain) }
    }

    val lead = outputSlotOf(primary.start, frameRate)
    if (lead > 0) {
      val padded = "vlead"
      graph.chain(
        listOf(current),
        listOf(
          FilterNode(
            "tpad",
            "start" to lead.toString(),
            "color" to padColor,
          ),
        ),
        padded,
      )
      current = padded
    }

    val transfer = negotiated.hdrTransfer
    var side = if (dissolve.isEmpty) null else dissolve.join()
    current = compositionEffects(effectsUnderFill, current, firstIndex = 0)
    side = side?.let { compositionEffects(effectsUnderFill, it, firstIndex = 0, lane = SIDE_LANE) }
    if (deferFill) {
      current = flattened(current, "")
      side = side?.let { flattened(it, SIDE_LANE) }
      current = side?.let { dissolve.blend(current, it) } ?: current
      current = layered(mixColourEdges(current))
      current = compositionEffects(effectsOverFill, current, firstIndex = effectsUnderFill.size)
      if (effectsOverFill.isNotEmpty()) current = graph.restateGrade(current, "vgradeover", transfer)
    } else {
      current = side?.let { dissolve.blend(current, it) } ?: current
      current = layered(mixColourEdges(current))
      current = compositionEffects(effectsOverFill, current, firstIndex = effectsUnderFill.size)
      if (negotiated.compositionEffects.isNotEmpty()) current = graph.restateGrade(current, "vgrade", transfer)
    }

    val out = "vout"
    val tags = if (laidColor.writesBt709) listOf(bt709Tags()) else emptyList()
    val trim = FilterNode("trim", "end" to formatSeconds(duration.seconds()))
    val held = if (layers.isEmpty) negotiated.heldTailNodes() else emptyList()
    graph.chain(listOf(current), held + listOf(trim, SETPTS) + tags, out)
    return out
  }

  private fun layered(primary: String): String {
    if (layers.isEmpty) return primary
    val held = negotiated.heldTailNodes()
    val base = if (held.isEmpty()) primary else "vheld".also { graph.chain(listOf(primary), held, it) }
    return layers.mixOnto(base)
  }

  private fun flattened(
    read: String,
    lane: String,
  ): String {
    val graded = graph.restateGrade(read, "vgrade$lane", negotiated.hdrTransfer)
    return graph.flattenOntoFill(graded, negotiated, frameRate, pixelFormat, sidecars, lane)
  }

  private fun mixColourEdges(
    read: String,
    trackIndex: Int = 0,
  ): String {
    val edges =
      tracks[trackIndex]
        .clips
        .filter { slotsOf(it) > 0 }
        .flatMap { clip ->
          listOfNotNull(
            clip.transitionIn?.let { it to MixSide.Later },
            clip.transitionOut?.let { it to MixSide.Earlier },
          ).filter { (edge, _) -> !edge.slots.isEmpty() && edge.partner is TransitionPartner.Colour }
        }
    if (edges.isEmpty()) return read

    var current = "vmixin".also { graph.chain(listOf(read), listOf(mixFormat), it) }
    edges.forEach { (edge, side) ->
      val partner = edge.partner
      check(partner is TransitionPartner.Colour) { "A backend that draws a clip partner is not opted in yet." }
      val colour = inputs.size
      inputs += InputSpec(colourFrameInput(partner.color, output.size, frameRate, duration, pixelFormat))
      current =
        "vmix$colour".also {
          graph.mixColourEdge(
            current,
            "$colour:v",
            it,
            edge,
            frameRate,
            side,
            output.size,
            pixelFormat,
            lightMix(),
          )
        }
    }
    return current
  }

  private fun compositionEffects(
    effects: List<ResolvedEffect>,
    read: String,
    firstIndex: Int,
    lane: String = "",
    format: String = pixelFormat,
  ): String {
    var current = read
    var grid = ChromaGrid.Subsampled.after(listOf(FilterNode("format", "pix_fmts" to format)))
    effects.forEachIndexed { offset, resolved ->
      val fragment = resolved.effect.fragment
      sidecars += fragment.sidecars
      val label = "v${lane}fx${firstIndex + offset}"
      val merge = fragment.merge
      val crop = fragment.crop
      if (fragment.laysBranches) {
        graph.branches(current, fragment, label, Duration.ZERO, liveChain)
      } else if (crop != null) {
        graph.cropped(current, fragment, crop, label, grid, format) { aux, name -> auxPads(aux, name) }
      } else if (merge == null) {
        graph.chain(listOf(current), (fragment.chain + fragment.post).ifEmpty { listOf(NULL_VIDEO) }, label)
      } else {
        val input =
          if (fragment.chain.isEmpty()) {
            current
          } else {
            "${label}pre".also { graph.chain(listOf(current), fragment.chain, it) }
          }
        val merged = merge.onFrame(format, grid.after(fragment.chain))
        graph.chain(listOf(input) + auxPads(fragment.auxInputs, label), listOf(merged) + fragment.post, label)
      }
      if (crop == null) grid = grid.after(fragment.branches.flatMap { it.nodes } + fragment.chain + fragment.post)
      current = label
    }
    return current
  }

  private fun buildClip(
    clip: ResolvedClip,
    index: Int,
    branch: String,
    slots: Long,
    trackIndex: Int = 0,
    window: PrimaryWindow? = null,
  ): String {
    val layer = tracks[trackIndex].layer
    val name = if (layer == null) "v$index" else "l${trackIndex}v$index"
    var pad = branch
    var merged = 0
    val windowed = window?.windowed(index) == true
    val clockOrigin =
      when {
        window == null -> clip.readClockOrigin(frameRate)
        windowed -> Duration.ZERO
        else -> clip.readClockOrigin(frameRate) - window.time
      }
    val rebasedFrom: Duration? =
      when {
        window == null -> Duration.ZERO
        windowed -> window.clipStart(index)
        else -> null
      }
    val opening =
      when {
        window == null || (windowed && window.clipStart(index) == Duration.ZERO) -> WINDOW_CLOCK
        windowed -> "($WINDOW_CLOCK-${formatSeconds(window.clipStart(index).seconds())})"
        else -> "0"
      }
    val pending = clip.readAt(frameRate, opening).toMutableList()

    val transfer = clip.info.video?.hdrTransfer
    if (negotiated.hdr == ResolvedHdr.ToneMap && transfer != null && clip.shutter == null) {
      val toneMap = toneMapFragment(transfer)
      sidecars += toneMap.sidecars
      pending += toneMap.chain
    }
    if (laidColor.writesBt709) sdColors[clip.source]?.let { pending += it.toBt709Nodes(clip.decodedFrame) }
    var grid = ChromaGrid.Subsampled.after(pending)

    val blackBars = layer == null && negotiated.fill is Fill.Blurred && clip.placement.canvases.isNotEmpty()

    val clipEffects = if (hoistedLook == null || layer != null) clip.effects else emptyList()
    var squared = false
    clipEffects.forEachIndexed { effectIndex, resolved ->
      if (!squared && resolved.stage.takesSquarePixels) {
        squared = true
        val squaring = clip.squaringNodes()
        pending += squaring
        grid = grid.after(squaring)
      }
      val fragment = resolved.effect.fragment
      sidecars += fragment.sidecars
      val crop = fragment.crop
      if (crop != null || fragment.laysBranches) {
        val label = "${name}m$merged"
        val read = if (pending.isEmpty()) pad else "${label}in".also { graph.chain(listOf(pad), pending, it) }
        pending.clear()
        pad =
          if (crop != null) {
            graph.cropped(
              read,
              fragment,
              crop,
              label,
              grid,
              pixelFormat,
            ) { aux, name -> auxPads(aux, name, rebasedFrom) }
          } else {
            grid = grid.after(fragment.branches.flatMap { it.nodes } + fragment.chain + fragment.post)
            label.also { graph.branches(read, fragment, it, clockOrigin, liveChain) }
          }
        merged++
        return@forEachIndexed
      }
      pending += fragment.chain
      val drawnOn = grid.after(fragment.chain)
      grid = drawnOn.after(fragment.post)
      val merge = fragment.merge
      if (merge == null) {
        pending += fragment.post
        val canvas = clip.canvasEffectIndices.indexOf(effectIndex)
        if (canvas >= 0) {
          val placed = clip.placement.canvases[canvas]
          val built =
            when {
              blackBars -> clearCanvasNodes(placed, pixelFormat)
              layer != null -> canvasNodes(placed, transparentColor(), alphaPixelFormat(pixelFormat))
              else -> canvasNodes(placed, padColor, tailPixelFormat)
            }
          pending += built
          grid = grid.after(built)
        }
        return@forEachIndexed
      }
      val prepared = "${name}m${merged}pre"
      graph.chain(listOf(pad), pending.ifEmpty { listOf(NULL_VIDEO) }, prepared)
      pending.clear()

      val label = "${name}m$merged"
      val placed = merge.onFrame(pixelFormat, drawnOn)
      graph.chain(
        listOf(prepared) + auxPads(fragment.auxInputs, label, rebasedFrom),
        listOf(placed) + fragment.post,
        label,
      )
      pad = label
      merged++
    }

    if (blackBars) {
      val read = "v${index}clear"
      graph.chain(listOf(pad), pending.ifEmpty { listOf(NULL_VIDEO) }, read)
      pending.clear()
      pad = graph.overBlack(read, "v$index", pixelFormat, grid)
    }

    if (laidColor.tagsUntagged && clip.source in untaggedSources && clip.source !in sdColors) pending += bt709Tags()

    val rect = clip.drawnIn(output.size)
    if (layer != null) {
      pending += layerTailNodes(rect, layer.pixelRectIn(output.size), output.size, frameRate, pixelFormat, slots)
      return name.also { graph.chain(listOf(pad), pending, it) }
    }
    val fill = negotiated.fill
    val hasAlpha = clip.info.video?.hasAlpha == true
    if (fill is Fill.Blurred && (clip.placement.showsBlurredFill(output.size) || hasAlpha)) {
      val tail = TrailingFrames(frameRate, tailPixelFormat, slots, negotiated.hdrTransfer, hasAlpha)
      return graph.blurredTail(pad, pending, fill, rect, output.size, "v$index", tail, grid, sidecars)
    }

    pending += tailNodes(output.size, rect, padColor, frameRate, tailPixelFormat, slots, grid)
    return "v$index".also { graph.chain(listOf(pad), pending, it) }
  }

  private fun auxPads(
    auxInputs: List<AuxInput>,
    label: String,
    rebasedFrom: Duration? = Duration.ZERO,
  ): List<String> = graph.auxPads(inputs, auxInputs, label, rebasedFrom)

  private val liveChain: ((LiveInput, Duration, String) -> Unit)? =
    { input: LiveInput, origin: Duration, output: String ->
      val index = inputs.size
      inputs += InputSpec(source = InputSource.Live(input, origin))
      graph.chain(listOf("$index:v"), liveInputNodes(input, index), output)
    }.takeIf { readsLivePlanes }

  private fun slotsOf(clip: ResolvedClip): Long = clip.pictureSlots(frameRate)

  private val mixFormat = FilterNode("format", "pix_fmts" to pixelFormat)

  private fun lightMix(): LightMix? = negotiated.hdrTransfer?.let { LightMix(it, mixFormat, sidecars) }

  private companion object {
    val SETPTS = RESTART_PTS
    val NULL_VIDEO = FilterNode("null")
    const val SIDE_LANE = "s"
  }
}

private val ResolvedComposition.buildsCanvas: Boolean
  get() = tracks.first().clips.any { it.placement.readsCanvas }
