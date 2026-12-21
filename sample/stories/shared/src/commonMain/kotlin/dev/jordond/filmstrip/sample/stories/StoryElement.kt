package dev.jordond.filmstrip.sample.stories

import dev.jordond.filmstrip.compose.overlay.OverlayTransform
import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.effects.overlay.OverlayAnimation
import dev.jordond.filmstrip.sample.visibleWindow

internal sealed interface StoryContent {
  data class Caption(
    val text: String,
    val face: StoryFace = StoryFace.Type,
    val color: Int = WHITE,
    val plate: StoryPlate = StoryPlate.None,
    val align: StoryAlign = StoryAlign.Center,
    val entrance: StoryEntrance = StoryEntrance.None,
  ) : StoryContent

  data class Sticker(
    val kind: StoryStickerKind,
    val style: Int = 0,
  ) : StoryContent

  companion object {
    const val WHITE: Int = 0xFFFFFFFF.toInt()

    val PALETTE: List<Int> =
      listOf(
        WHITE,
        0xFF000000.toInt(),
        0xFFFFB627.toInt(),
        0xFFFF4F3F.toInt(),
        0xFFFF7BA0.toInt(),
        0xFF38E1FF.toInt(),
        0xFF5BE37D.toInt(),
        0xFF8A6BFF.toInt(),
      )
  }
}

internal inline fun <reified T : Enum<T>> T.next(): T = enumValues<T>().let { it[(ordinal + 1) % it.size] }

internal enum class StoryFace { Type, Display, Pixel, Script, Serif }

internal enum class StoryPlate { None, Solid, Translucent }

internal enum class StoryAlign { Start, Center, End }

internal data class StoryElement(
  val id: Int,
  val content: StoryContent,
  val transform: OverlayTransform = OverlayTransform(),
  val timed: Boolean = false,
  val startSeconds: Float = 0f,
  val endSeconds: Float = 0f,
) {
  val window: TimeRange?
    get() = visibleWindow(timed, startSeconds, endSeconds)

  val animation: OverlayAnimation?
    get() = (content as? StoryContent.Caption)?.entrance?.animation
}
