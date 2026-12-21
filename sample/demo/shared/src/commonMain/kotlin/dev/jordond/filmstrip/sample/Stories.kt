package dev.jordond.filmstrip.sample

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.jordond.filmstrip.color.ArgbColor
import dev.jordond.filmstrip.compose.overlay.OverlayTransform
import dev.jordond.filmstrip.effects.overlay.OverlayBaker

internal sealed interface StoryContent {
  data class Caption(
    val text: String,
    val font: StoryFont = StoryFont.Type,
    val color: ArgbColor = EditState.WHITE,
    val plate: ArgbColor? = null,
  ) : StoryContent

  data class Sticker(
    val sticker: StorySticker,
  ) : StoryContent
}

internal enum class StoryFont { Display, Type, Pixel }

internal data class StoryElement(
  val id: Int,
  val content: StoryContent,
  val transform: OverlayTransform = OverlayTransform(),
  val timed: Boolean = false,
  val startSeconds: Float = 0f,
  val endSeconds: Float = 0f,
)

@Stable
public class StoryOverlays {
  internal var elements: List<StoryElement> by mutableStateOf(emptyList())
    private set

  internal var selectedId: Int? by mutableStateOf(null)

  internal fun bakerOn(stage: OverlayBaker): OverlayBaker =
    OverlayBaker { output -> if (elements.isEmpty()) emptyList() else stage.bake(output) }

  internal var onChange: () -> Unit = {}

  private var nextId = 0

  internal val selected: StoryElement?
    get() = elements.firstOrNull { it.id == selectedId }

  internal fun addCaption(text: String = "Your text") {
    add(StoryContent.Caption(text))
  }

  internal fun addSticker(sticker: StorySticker) {
    add(StoryContent.Sticker(sticker))
  }

  internal fun update(
    id: Int,
    change: (StoryElement) -> StoryElement,
  ) {
    elements = elements.map { if (it.id == id) change(it) else it }
    onChange()
  }

  internal fun remove(id: Int) {
    elements = elements.filterNot { it.id == id }
    if (selectedId == id) selectedId = null
    onChange()
  }

  internal fun clear() {
    elements = emptyList()
    selectedId = null
    onChange()
  }

  private fun add(content: StoryContent) {
    val id = nextId++
    elements = elements + StoryElement(id, content)
    selectedId = id
    onChange()
  }
}
