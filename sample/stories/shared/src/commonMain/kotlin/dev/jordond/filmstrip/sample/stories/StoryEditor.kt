package dev.jordond.filmstrip.sample.stories

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.jordond.filmstrip.compose.overlay.OverlayTransform
import dev.jordond.filmstrip.geometry.Anchor
import dev.jordond.filmstrip.media.MediaSource
import kotlin.math.hypot

internal enum class StoryTool { None, Text, Stickers, Draw, Export }

internal data class TextDraft(
  val id: Int?,
  val caption: StoryContent.Caption,
  val scale: Float = 1f,
)

@Stable
internal class StoryEditor {
  val story: StoryState = StoryState()

  var source: MediaSource? by mutableStateOf(null)
    private set

  var sourcePicked: Boolean = false
    private set

  fun open(
    source: MediaSource?,
    picked: Boolean = false,
  ) {
    sourcePicked = picked
    this.source = source
  }

  var tool: StoryTool by mutableStateOf(StoryTool.None)

  var gesturing: Boolean by mutableStateOf(false)
    private set

  var guides: Snap? by mutableStateOf(null)
    private set

  var overBin: Boolean by mutableStateOf(false)
    private set

  var draft: TextDraft? by mutableStateOf(null)

  var brush: StoryBrush by mutableStateOf(StoryBrush.Pen)

  var strokeColor: Int by mutableStateOf(StoryContent.WHITE)

  var strokeWidthDp: Float by mutableStateOf(StoryStroke.DEFAULT_WIDTH_DP)

  var pendingStroke: StoryStroke? by mutableStateOf(null)
    private set

  var drawnStrokes: Int by mutableStateOf(0)
    private set

  private var pressedSelected = false
  private var heldMoved = false
  private var heldFrom: Anchor? = null

  fun pressed(id: Int) {
    pressedSelected = story.selectedId == id
    story.select(id)
  }

  fun openText(id: Int? = null) {
    val element = story.elements.firstOrNull { it.id == id }
    val caption = element?.content as? StoryContent.Caption
    draft =
      if (caption ==
        null
      ) {
        TextDraft(null, StoryContent.Caption(""))
      } else {
        TextDraft(id, caption, element.transform.scale)
      }
    tool = StoryTool.Text
  }

  fun editDraft(change: (StoryContent.Caption) -> StoryContent.Caption) {
    draft = draft?.let { it.copy(caption = change(it.caption)) }
  }

  fun closeText() {
    val written = draft ?: return
    draft = null
    tool = StoryTool.None
    val id = written.id
    val before = story.elements.firstOrNull { it.id == id }
    when {
      written.caption.text.isBlank() -> {
        id?.let(story::remove)
      }
      id == null -> {
        story.add(written.caption, OverlayTransform(scale = written.scale))
      }
      before?.content == written.caption && before.transform.scale == written.scale -> {
        Unit
      }
      else -> {
        story.update(id) {
          val placed = it.transform
          it.copy(
            content = written.caption,
            transform = OverlayTransform(placed.center, written.scale, placed.rotationDegrees),
          )
        }
      }
    }
  }

  fun openDraw() {
    story.select(null)
    drawnStrokes = 0
    tool = StoryTool.Draw
  }

  fun closeDraw() {
    pendingStroke = null
    tool = StoryTool.None
  }

  fun openExport() {
    closeText()
    closeDraw()
    tool = StoryTool.Export
  }

  fun strokeStarted(point: Anchor) {
    pendingStroke = StoryStroke(listOf(point), brush, strokeColor, strokeWidthDp)
  }

  fun strokeMoved(point: Anchor) {
    pendingStroke = pendingStroke?.let { it.copy(points = it.points + point) }
  }

  fun strokeEnded() {
    val stroke = pendingStroke ?: return
    pendingStroke = null
    story.addStroke(stroke)
    drawnStrokes++
  }

  fun undoStroke() {
    if (drawnStrokes == 0) return
    drawnStrokes--
    story.undo()
  }

  fun moved(
    id: Int,
    transform: OverlayTransform,
  ) {
    val snap = snapped(transform)
    story.transform(id, snap.transform)
    if (gesturing) {
      heldMoved = true
      guides = snap
      overBin = snap.transform.center != heldFrom && isOverBin(snap.transform.center)
    }
  }

  fun gesture(
    id: Int,
    active: Boolean,
  ) {
    gesturing = active
    story.gesture(active, discard = id.takeIf { !active && overBin })
    if (active) {
      heldMoved = false
      heldFrom =
        story.elements
          .firstOrNull { it.id == id }
          ?.transform
          ?.center
      return
    }
    val tapped = pressedSelected && !heldMoved
    pressedSelected = false
    guides = null
    overBin = false
    if (tapped) tapped(id)
  }

  private fun tapped(id: Int) {
    when (val content = story.elements.firstOrNull { it.id == id }?.content) {
      is StoryContent.Caption -> openText(id)
      is StoryContent.Sticker -> if (content.kind.styles > 1) story.update(id) { it.copy(content = content.stepped()) }
      null -> Unit
    }
  }
}

internal fun isOverBin(center: Anchor): Boolean =
  hypot(center.x - BIN_CENTER.x, (center.y - BIN_CENTER.y) / STORY_ASPECT.value) <= BIN_RADIUS

internal val BIN_CENTER: Anchor = Anchor(0.5f, 0.9f)

internal const val BIN_RADIUS: Float = 0.08f
