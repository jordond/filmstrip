@file:OptIn(ExperimentalWasmJsInterop::class)

package dev.jordond.filmstrip.webcodecs.internal.preview

import dev.jordond.filmstrip.InternalFilmstripApi
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.outputSlotOf
import dev.jordond.filmstrip.export.Adjustment
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media.HdrTransfer
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.transform.internal.KeyAsk
import dev.jordond.filmstrip.transform.internal.SHUTTER_REACH
import dev.jordond.filmstrip.transform.internal.SyncNeighbours
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedComposition
import dev.jordond.filmstrip.transform.internal.resolve.drawsSameFormatAs
import dev.jordond.filmstrip.transform.internal.stillLimitAdjustments
import dev.jordond.filmstrip.webcodecs.internal.BrowserRender
import dev.jordond.filmstrip.webcodecs.internal.ClipKey
import dev.jordond.filmstrip.webcodecs.internal.FrameSampler
import dev.jordond.filmstrip.webcodecs.internal.FrameWindow
import dev.jordond.filmstrip.webcodecs.internal.RenderedClip
import dev.jordond.filmstrip.webcodecs.internal.ShownFrame
import dev.jordond.filmstrip.webcodecs.internal.SourceCache
import dev.jordond.filmstrip.webcodecs.internal.StillSamples
import dev.jordond.filmstrip.webcodecs.internal.browserRenderOf
import dev.jordond.filmstrip.webcodecs.internal.interop.VideoSample
import dev.jordond.filmstrip.webcodecs.internal.microseconds
import dev.jordond.filmstrip.webcodecs.internal.render.BrowserCompositor
import dev.jordond.filmstrip.webcodecs.internal.render.LayerSide
import dev.jordond.filmstrip.webcodecs.internal.render.TransitionSide
import dev.jordond.filmstrip.webcodecs.internal.solidSample
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.js.ExperimentalWasmJsInterop
import kotlin.time.Duration
import kotlin.time.Duration.Companion.microseconds

/**
 * A lowered composition a preview draws frames out of, one position at a time.
 *
 * The graph is the export's own: the same [browserRenderOf] lowering, the same [BrowserCompositor]
 * pass and the same decoded frames, so the bytes a surface draws are the bytes the encoder would
 * take. Nothing here presents anything, because the browser surface draws the read-back pixels
 * itself.
 *
 * Two decoders reach one clip. Playback pulls a forward run into a bounded window, and a read-back
 * away from the playhead lands on a sampler of its own, so asking for a frame elsewhere neither
 * uses nor discards what playback is holding. Windows and samplers are keyed by track and clip, so
 * a layer decodes beside the primary track on its own windows.
 *
 * Not thread safe in the sense that matters here: every entry point that touches the compositor or
 * the window takes the same lock, so two frames are never drawn into one canvas at once. A flush or
 * a release arriving while one of them is suspended over a decoder leaves its work for whoever holds
 * the lock to settle on the way out, rather than pulling the state out from under it.
 */
@InternalFilmstripApi
public class BrowserPreview internal constructor(
  resolved: ResolvedComposition,
  render: BrowserRender,
) {
  private val sources = SourceCache()
  private val readbackSamplers = mutableMapOf<ClipKey, FrameSampler>()
  private val playbackSamplers = mutableMapOf<ClipKey, FrameSampler>()
  private val windows = mutableListOf<FrameWindow>()
  private val stills = StillSamples(render.textureSide, STILL_PICTURES)
  private val oriented = HashMap<RenderedClip, RenderedClip>()
  private val lock = Mutex()

  private var render: BrowserRender = render
  private var compositor: BrowserCompositor? = null
  private var audio: BrowserAudioPreview? = null
  private var released = false
  private var flushRequested = false

  /**
   * The plan the frames are drawn from, which a parameter swap replaces.
   */
  public var resolved: ResolvedComposition = resolved
    private set

  /**
   * What the browser could not keep of the still images drawn so far, as adjustments.
   */
  public val stillAdjustments: List<Adjustment> get() = stills.limits.stillLimitAdjustments()

  /**
   * The frame the composition outputs, which is the frame [frameAt] hands back.
   */
  public val outputSize: Size get() = Size(render.width, render.height)

  /**
   * The output frame rate, which is the grid every position snaps to.
   */
  public val frameRate: FrameRate get() = render.frameRate

  /**
   * Whether anything in this composition contributes audible audio that this page can decode.
   *
   * A page with no `AudioDecoder` has nothing to play it with, so its preview runs silently on wall time.
   */
  public val carriesAudio: Boolean
    get() =
      browserCanDecodeAudio() &&
        render.audioFormat != null &&
        (
          render.mixAudioEffects.isNotEmpty() ||
            render.audioTracks.any { track -> track.clips.any { it.gain.peak > 0f && it.audioTrack != null } }
        )

  /**
   * The live audio graph for this composition, built on first use, or null when nothing here is
   * audible.
   *
   * Built lazily rather than with the preview, because an `AudioContext` costs a hardware clock and
   * a silent composition never needs one.
   */
  public fun audio(): BrowserAudioPreview? {
    if (released || !carriesAudio) return null
    return audio ?: BrowserAudioPreview(
      tracks = { render.audioTracks },
      sources = sources,
      mixEffects = { render.mixAudioEffects },
      channelCount = render.audioFormat?.channelCount ?: STEREO_CHANNELS,
    ).also { audio = it }
  }

  internal val buffered: Int get() = windows.sumOf { it.size }

  internal val closedFrames: Int get() = windows.sumOf { it.closed }

  internal val openedFrames: Int get() = windows.sumOf { it.opened }

  internal val readbackSamplerCount: Int get() = readbackSamplers.size

  internal val drawnAtUs: Double? get() = compositor?.compositionUs

  internal val tableTextures: List<JsAny> get() = compositor?.tableTextures.orEmpty()

  /**
   * Draws the frame at [position] and reads it back, or null when the composition has none there.
   *
   * The position is snapped to the output frame grid first, so the decoded frame chosen is the one
   * the export pipeline fills that same slot with. A slot in front of a primary track that starts
   * late draws the fill alone, as the export does.
   */
  public suspend fun frameAt(position: Duration): PreviewFrame? =
    exclusively { draw(position) { pass, us -> pass.readFrame(render, us) } }

  /**
   * The HDR grade this preview composites on, or null when it composites in SDR.
   */
  public val hdrTransfer: HdrTransfer? get() = render.hdrTransfer

  /**
   * Draws the frame at [position] the way [frameAt] does and reads it as the ten-bit codes an export encodes, or null
   * when the composition has no frame there or composites in SDR.
   */
  public suspend fun codesAt(position: Duration): PreviewCodes? =
    exclusively { draw(position) { pass, us -> pass.readCodes(render, us) } }

  /**
   * Decodes ahead of [from], up to the window's bound.
   *
   * Called on a loose interval while playback runs. A position the window cannot reach by reading
   * forward, such as one behind what it already holds, reseats it on a fresh decoder.
   */
  public suspend fun fillAhead(from: Duration) {
    exclusively { decodeAhead(from) }
  }

  /**
   * Closes every frame the look-ahead is holding and drops its decoder.
   *
   * A decode already under way keeps the frames it is mid-way through taking, and they are closed
   * with the rest of the window the moment that decode finishes.
   */
  public fun flush() {
    if (released) return
    if (lock.tryLock()) {
      try {
        clearWindows()
      } finally {
        lock.unlock()
      }
    } else {
      flushRequested = true
    }
  }

  /**
   * The sync samples of [source] on either side of the time [ask] names, read inside the reach [ask] carries.
   *
   * Null when the source cannot be read or the preview is released. A relaxed seek reads these through the shared
   * landing rule and never picks a sync sample of its own.
   */
  public suspend fun syncNeighbours(
    source: MediaSource,
    ask: KeyAsk,
  ): SyncNeighbours? = exclusively { sources.open(source)?.syncNeighbours(ask) }

  /**
   * Swaps in the effect parameters [next] carries, for every frame drawn from here on.
   *
   * The plan is lowered again through the export's own lowering and the result replaces the
   * standing one. A change that moves the output frame or the grade is refused, because the
   * compositor is built against both and the caller has to rebuild instead.
   *
   * @param next The same timeline, lowered again with different effect parameters.
   * @param edit The edit [next] was lowered from, which the lowering reads clip geometry off.
   * @return true when the preview now draws [next], false when it has to be rebuilt.
   */
  public suspend fun updateParameters(
    next: ResolvedComposition,
    edit: Composition,
  ): Boolean = exclusively { swap(next, edit) } ?: false

  /**
   * Closes every frame, decoder, source and GL object this preview opened.
   *
   * A draw or a decode already under way finishes against the state it started on, and the teardown
   * runs the moment it lets the lock go. Nothing entered from here on gets that far.
   */
  public fun release() {
    if (released) return
    released = true
    if (lock.tryLock()) {
      try {
        teardown()
      } finally {
        lock.unlock()
      }
    }
  }

  private suspend fun <T> exclusively(work: suspend () -> T): T? =
    lock.withLock {
      if (released) return@withLock null
      try {
        work()
      } finally {
        settle()
      }
    }

  private fun settle() {
    if (released) {
      teardown()
    } else if (flushRequested) {
      flushRequested = false
      clearWindows()
    }
  }

  private fun clearWindows() {
    windows.forEach(FrameWindow::clear)
  }

  private fun teardown() {
    flushRequested = false
    clearWindows()
    audio?.release()
    audio = null
    compositor?.release()
    compositor = null
    readbackSamplers.clear()
    playbackSamplers.clear()
    sources.close()
  }

  private fun swap(
    next: ResolvedComposition,
    edit: Composition,
  ): Boolean {
    if (!resolved.drawsSameFormatAs(next)) return false

    val incoming = browserRenderOf(next, edit)
    if (incoming.clips.size != render.clips.size) return false
    if (incoming.layers.map { it.clips.size } != render.layers.map { it.clips.size }) return false

    if (incoming.fill != render.fill) {
      compositor?.release()
      compositor = null
    }
    compositor?.forgetUploads()
    stills.forget()
    oriented.clear()
    render = incoming
    resolved = next
    return true
  }

  private suspend fun <T> draw(
    position: Duration,
    read: suspend (BrowserCompositor, Double) -> T?,
  ): T? {
    val layers = mutableListOf<Taken>()
    try {
      render.leadAt(position)?.let { return fillFrame(it, takeLayers(position, layers) ?: return null, read) }
      val slot = render.previewSlotAt(position) ?: return null
      val own = take(slot) ?: return null
      try {
        val other = slot.partner
        val taken = if (other == null) null else take(other) ?: return null
        try {
          val side =
            if (other == null ||
              taken == null
            ) {
              null
            } else {
              TransitionSide(taken.clip, taken.sample, taken.reference)
            }
          val sides = takeLayers(position, layers) ?: return null
          return composite(slot, own, side, sides, read)
        } finally {
          taken?.release()
        }
      } finally {
        own.release()
      }
    } finally {
      layers.forEach(Taken::release)
    }
  }

  private suspend fun takeLayers(
    position: Duration,
    taken: MutableList<Taken>,
  ): List<LayerSide>? {
    val written = render.writtenSlotOf(position)
    return render.layerSlotsAt(written).map { (layer, slot) ->
      val frame = take(slot) ?: return null
      taken += frame
      val behind = slot.partner?.let { take(it) ?: return null }
      behind?.let { taken += it }
      val other = behind?.let { TransitionSide(it.clip, it.sample, it.reference) }
      LayerSide(layer, frame.clip, frame.sample, other, frame.reference)
    }
  }

  private suspend fun take(slot: PreviewSlot): Taken? {
    val sourceUs = slot.sourceUs
    val solid = (slot.clip.source as? MediaSource.Solid)?.let(::solidSample)
    if (solid != null) return Taken(slot.clip, ShownFrame(solid), owned = true)
    val still = slot.clip.source as? MediaSource.Image
    if (still != null) {
      val opened = stills.open(slot.clip, still.image)
      val upright = oriented.getOrPut(slot.clip) { slot.clip.orientedAs(opened.orientation) }
      return Taken(upright, ShownFrame(opened.sample), owned = true, opened.release)
    }

    val window = windows.firstOrNull { it.holds(slot.key) && it.blursFrom == slot.clip.blursFrom }
    val ready =
      if (window != null) {
        window.advanceTo(sourceUs)
        if (window.reaches(sourceUs)) window.shownAt(sourceUs) else null
      } else {
        null
      }
    if (ready != null) return Taken(slot.clip, ready, owned = false)
    val own = sampler(readbackSamplers, slot)?.shownAt(sourceUs, slot.clip) ?: return null
    return Taken(slot.clip, own, owned = true)
  }

  private suspend fun decodeAhead(from: Duration) {
    val slot = render.previewSlotAt(from) ?: return
    val wanted = wantedAt(slot, outputSlotOf(from, render.frameRate), render.writtenSlotOf(from))
    windows
      .filter { window -> window.key != null && wanted.none { it.key == window.key } }
      .forEach(FrameWindow::clear)
    for (target in wanted) {
      if (released || flushRequested) return
      if (target.clip.source is MediaSource.Solid || target.clip.source is MediaSource.Image) continue
      val sourceUs = target.sourceUs
      val window =
        windows.firstOrNull { it.key == target.key } ?: windows.firstOrNull { it.key == null }
          ?: FrameWindow(PREVIEW_LOOK_AHEAD).also(windows::add)
      val blursAlike = window.blursFrom == target.clip.blursFrom
      if (!window.holds(target.key) || !blursAlike || window.startsAfter(sourceUs)) {
        val sampler = sampler(playbackSamplers, target) ?: continue
        val startUs = target.clip.lookBackFrom(sourceUs)
        window.seat(target.key, sampler.stream(startUs, target.clip.trimEndUs), startUs, target.clip.blursFrom)
      }
      window.advanceTo(sourceUs)
      window.fill()
    }
  }

  private fun wantedAt(
    slot: PreviewSlot,
    position: Long,
    written: Long,
  ): List<PreviewSlot> {
    val ahead =
      render.clips.withIndex().filter { (index, clip) ->
        index > slot.key.clip && clip.frames > 0 && clip.firstSlot - position in 1..PREVIEW_LOOK_AHEAD
      }
    val layersAhead =
      render.layers.withIndex().filter { it.value.draws }.flatMap { (track, layer) ->
        layer.clips
          .withIndex()
          .filter { (_, clip) -> clip.firstSlot - written in 1..PREVIEW_LOOK_AHEAD }
          .map { (index, clip) -> PreviewSlot(render, ClipKey(track + 1, index), clip, 0) }
      }
    val primary =
      listOfNotNull(slot, slot.partner) + ahead.map { (index, clip) -> PreviewSlot(render, primaryKey(index), clip, 0) }
    return primary + render.layerSlotsAt(written).map { it.second } + layersAhead
  }

  private suspend fun <T> composite(
    slot: PreviewSlot,
    own: Taken,
    partner: TransitionSide?,
    layers: List<LayerSide>,
    read: suspend (BrowserCompositor, Double) -> T?,
  ): T? {
    val pass = compositor()
    pass.clip(own.clip)
    pass.draw(
      own.sample,
      slot.outputUs,
      render.compositionOverlays,
      render.compositionPasses,
      render.compositionPassesOverOverlays,
      partner,
      layers,
      slot.writtenUs,
      own.reference,
    )
    return read(pass, slot.writtenUs)
  }

  private suspend fun <T> fillFrame(
    outputUs: Double,
    layers: List<LayerSide>,
    read: suspend (BrowserCompositor, Double) -> T?,
  ): T? {
    val pass = compositor()
    pass.drawFill(
      outputUs,
      render.compositionOverlays,
      render.compositionPasses,
      render.compositionPassesOverOverlays,
      layers,
    )
    return read(pass, outputUs)
  }

  private fun compositor(): BrowserCompositor =
    compositor ?: BrowserCompositor
      .create(render.width, render.height, render.fill, render.hdrTransfer)
      .also { compositor = it }

  private suspend fun sampler(
    cache: MutableMap<ClipKey, FrameSampler>,
    slot: PreviewSlot,
  ): FrameSampler? {
    cache[slot.key]?.let { return it }
    val reader = sources.open(slot.clip.source) ?: return null
    return reader.sampler(tenBit = render.readsPlanes(slot.clip))?.also { cache[slot.key] = it }
  }
}

private class Taken(
  val clip: RenderedClip,
  private val frame: ShownFrame,
  private val owned: Boolean,
  private val onRelease: (() -> Unit)? = null,
) {
  val sample: VideoSample get() = frame.sample

  val reference: VideoSample? get() = frame.reference

  fun release() {
    if (owned) frame.close()
    onRelease?.invoke()
  }
}

private fun RenderedClip.lookBackFrom(sourceUs: Double): Double =
  if (shutter == null) sourceUs else maxOf(readStartUs, sourceUs - SHUTTER_REACH.microseconds())

/**
 * Lowers this plan for a preview, through the same lowering an export of [edit] runs.
 *
 * @param edit The edit this plan was resolved from. The lowering reads each clip's own geometry off
 *   it, which the resolved chain no longer carries as measurable specs.
 */
@InternalFilmstripApi
public fun ResolvedComposition.toBrowserPreview(edit: Composition): BrowserPreview =
  BrowserPreview(this, browserRenderOf(this, edit))

private const val STEREO_CHANNELS = 2

private const val STILL_PICTURES = 4
