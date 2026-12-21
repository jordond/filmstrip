package dev.jordond.filmstrip.sample

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.navigation3.runtime.NavBackStack
import dev.jordond.filmstrip.Filmstrip
import dev.jordond.filmstrip.diagnostics.BackendInfo
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.effect.EffectId
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.media.ImageSource
import dev.jordond.filmstrip.media.MediaInfo
import dev.jordond.filmstrip.media.MediaOutput
import dev.jordond.filmstrip.media.MediaSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlin.time.Duration

@Stable
public class SampleAppState(
  internal val filmstrip: Filmstrip,
  public val recorder: DiagnosticsRecorder = DiagnosticsRecorder(),
  private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main),
  private val release: (MediaOutput) -> Unit = ::releaseExport,
  private val download: suspend (SamplePreset) -> MediaSource = ::loadPreset,
) {
  public val edit: EditState = EditState()

  public val backends: List<BackendInfo> get() = filmstrip.backends

  public val backStack: NavBackStack<SampleRoute> = NavBackStack(SampleRoute.Start)

  public val sequence: Sequence = Sequence()

  var pickFailure: String? by mutableStateOf(null)
    private set
  private val presets = PresetLoader(scope, recorder, download)
  val loadingPreset: SamplePreset? get() = presets.loading

  public val preview: PreviewSession =
    PreviewSession(
      filmstrip = filmstrip,
      scope = scope,
      recorder = recorder,
      composition = ::previewComposition,
      spec = ::spec,
      duration = { editedDuration },
      frameRate = { options.frameRate ?: info?.video?.frameRate },
    )

  public val exports: ExportSession =
    ExportSession(
      filmstrip = filmstrip,
      scope = scope,
      recorder = recorder,
      release = release,
      composition = ::composition,
      spec = ::spec,
      onStart = preview::pause,
      onSucceeded = {
        backStack.remove(SampleRoute.Export)
        navigateTo(SampleRoute.Result)
      },
    )

  init {
    edit.stories.onChange = exports::reset
  }

  private val prober = ClipProber(filmstrip, scope, recorder, ::onEditChanged)

  private var activeToolState: EditorTool by mutableStateOf(EditorTool.Clip)

  var timelineView: TimelineView by mutableStateOf(TimelineView.Clip)

  var activeTool: EditorTool
    get() = activeToolState
    set(value) {
      val wasCroppingRect = croppingRect
      val wasPanning = panEnd != null
      activeToolState = value
      panEndState = null
      if (croppingRect != wasCroppingRect || wasPanning) preview.reload()
    }

  private var panEndState: PanEnd? by mutableStateOf(null)

  var panEnd: PanEnd?
    get() = panEndState
    set(value) {
      val changed = (value == null) != (panEndState == null)
      panEndState = value
      if (changed) preview.reload()
    }

  val croppingRect: Boolean
    get() = activeTool == EditorTool.Crop && edit.cropMode == CropMode.Rect

  public val options: ExportOptions = ExportOptions()

  public val frames: FrameGrab = FrameGrab(filmstrip, scope, recorder)

  public val device: DeviceCapabilities = DeviceCapabilities(filmstrip, scope, recorder)

  val probing: Boolean
    get() = sequence.clips.any { it.probing }

  val info: MediaInfo?
    get() = sequence.lead?.info

  val sourceFailure: String?
    get() = if (sequence.playable.isEmpty()) sequence.clips.firstNotNullOfOrNull { it.failure } else null

  val title: String
    get() = sequence.clips.singleOrNull()?.label ?: "${sequence.clips.size} clips"

  val canPlay: Boolean
    get() = sequence.playable.isNotEmpty() && !probing && preview.previewError == null

  val sourceAspect: Float
    get() {
      val shot =
        info
          ?.video
          ?.displaySize
          ?.aspect
          ?.takeIf { it > 0f } ?: DEFAULT_ASPECT
      return if (sequence.lead?.transform?.sideways == true) 1f / shot else shot
    }

  val editedDuration: Duration
    get() = sequence.duration ?: Duration.ZERO

  val editedDurationSeconds: Float
    get() = editedDuration.inWholeMilliseconds / 1000f

  fun onPicked(
    source: MediaSource?,
    label: String,
    preset: SamplePreset? = null,
  ) {
    if (source == null) return

    presets.cancel()
    openSource(source, label, preset)
  }

  private fun openSource(
    source: MediaSource,
    label: String,
    preset: SamplePreset?,
  ) {
    dropClips()
    pickFailure = null
    exports.reset()
    frames.clear()
    preview.stop()
    preview.positionSeconds = 0f
    edit.reset()
    activeTool = EditorTool.Clip
    timelineView = TimelineView.Clip
    addClip(source, label, preset)
    navigateTo(SampleRoute.Editor)
  }

  fun addClip(
    source: MediaSource,
    label: String,
    preset: SamplePreset? = null,
  ) {
    val clip = sequence.add(ClipContent.Video(source), label, preset)
    if (sequence.clips.size > 1) timelineView = TimelineView.Sequence
    pickFailure = null
    recorder.record("source.picked", "source" to (preset?.fileName ?: source.redactedName()))

    prober.probe(clip, source)
  }

  fun addImage(
    image: ImageSource,
    label: String,
  ) {
    added(sequence.add(ClipContent.Image(image), label), image.redactedName())
  }

  fun addSolid() {
    added(sequence.add(ClipContent.Solid, "Colour"), "a colour")
  }

  private fun added(
    clip: ClipEdit,
    name: String,
  ) {
    if (sequence.clips.size > 1) timelineView = TimelineView.Sequence
    pickFailure = null
    panEndState = null
    recorder.record("clip.added", "clip" to "${clip.id.value}", "source" to name)
    onEditChanged()
  }

  fun pickPreset(preset: SamplePreset) {
    loadPreset(preset) { source -> openSource(source, preset.name, preset) }
  }

  fun addPreset(preset: SamplePreset) {
    loadPreset(preset) { source -> addClip(source, preset.name, preset) }
  }

  private fun loadPreset(
    preset: SamplePreset,
    onLoaded: (MediaSource) -> Unit,
  ) {
    if (presets.loading == null) pickFailure = null
    presets.load(preset, onFailed = { pickFailure = it }, onLoaded = onLoaded)
  }

  fun addTrack(
    source: MediaSource,
    label: String,
    looping: Boolean = false,
    preset: SamplePreset? = null,
    kind: TrackKind = TrackKind.AudioBed,
  ) {
    val track = sequence.addTrack(label, kind)
    track.looping = looping
    addToTrack(track, source, label, preset)
  }

  fun addToTrack(
    track: TrackEdit,
    source: MediaSource,
    label: String,
    preset: SamplePreset? = null,
  ) {
    pickFailure = null
    recorder.record("track.picked", "source" to (preset?.fileName ?: source.redactedName()))
    prober.probe(sequence.addTo(track, ClipContent.Video(source), label, preset), source)
  }

  fun addMusic(preset: SamplePreset) {
    loadPreset(preset) { source -> addTrack(source, preset.name, looping = true, preset = preset) }
  }

  fun moveTrack(
    id: TrackId,
    by: Int,
  ) {
    sequence.moveTrack(id, sequence.tracks.indexOfFirst { it.id == id } + by)
    onEditChanged()
  }

  fun removeTrack(id: TrackId) {
    sequence.tracks
      .firstOrNull { it.id == id }
      ?.clips
      ?.forEach { prober.cancel(it.id) }
    sequence.removeTrack(id)
    onEditChanged()
  }

  fun removeClip(id: ClipId) {
    prober.cancel(id)
    sequence.remove(id)
    panEndState = null
    onEditChanged()
  }

  fun moveClip(
    id: ClipId,
    to: Int,
  ) {
    sequence.move(id, to)
    onEditChanged()
  }

  fun select(id: ClipId) {
    if (id != sequence.selected) panEnd = null
    sequence.select(id)
  }

  fun focusClip(id: ClipId) {
    select(id)
    val start = sequence.startOf(id) ?: return
    if (sequence.clipAt(preview.positionSeconds.asSeconds())?.id != id) {
      preview.seekTo(start.inWholeMilliseconds / 1000f)
    }
  }

  private fun dropClips() {
    prober.cancelAll()
    sequence.clear()
  }

  fun onPickFailed(message: String?) {
    pickFailure = message ?: "No reason given."
    recorder.record("source.pickFailed", "reason" to pickFailure.orEmpty())
  }

  fun onEditChanged() {
    exports.reset()
    preview.positionSeconds = preview.positionSeconds.coerceIn(0f, editedDurationSeconds)
    preview.reload()
  }

  fun navigateTo(route: SampleRoute) {
    if (backStack.lastOrNull() != route) backStack.add(route)
  }

  fun navigateBack() {
    if (backStack.lastOrNull() == SampleRoute.Editor) {
      closeProject()
      return
    }
    if (backStack.size <= 1) return
    backStack.removeLastOrNull()
  }

  fun openExport() {
    navigateTo(SampleRoute.Export)
  }

  fun openCapabilities() {
    navigateTo(SampleRoute.Capabilities)
    device.refresh()
  }

  fun openDiagnostics() {
    navigateTo(SampleRoute.Diagnostics)
  }

  fun closeProject() {
    preview.stop()
    frames.clear()
    exports.cancelExport()
    presets.cancel()
    dropClips()
    pickFailure = null
    exports.reset()
    backStack.clear()
    backStack.add(SampleRoute.Start)
  }

  fun composition(): Composition? = if (sequence.playable.isEmpty()) null else edit.composition(sequence)

  private fun previewComposition(): Composition? =
    if (sequence.playable.isEmpty()) {
      null
    } else {
      edit.composition(sequence, cropped = !croppingRect, unpanned = sequence.selected.takeIf { panEnd != null })
    }

  fun spec(): ExportSpec = options.spec()

  fun saveFrame() {
    val composition = composition() ?: return
    frames.save(composition, preview.positionSeconds.asSeconds())
  }

  fun parity(): List<Pair<EffectId, String>> =
    composition()
      ?.allEffects()
      .orEmpty()
      .map { it.id }
      .distinct()
      .map { id -> id to (filmstrip.parityOf(id)?.name ?: "unknown") }

  private companion object {
    const val DEFAULT_ASPECT = 16f / 9f
  }
}
