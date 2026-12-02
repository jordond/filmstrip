package dev.jordond.filmstrip.sample.stories

import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import dev.jordond.filmstrip.compose.ui.ComposedOverlayDefaults
import kotlin.math.roundToInt

internal enum class StoryShortcut(
  val keys: String,
  val does: String,
) {
  Text("T", "Add text"),
  Stickers("S", "Stickers"),
  Draw("D", "Draw"),
  Delete("Delete", "Remove the selection"),
  Escape("Esc", "Close the tool or clear the selection"),
  Undo("Ctrl Z", "Undo"),
  Redo("Ctrl Shift Z", "Redo"),
  PreviousLook(",", "Previous look"),
  NextLook(".", "Next look"),
  Play("Space", "Play or pause"),
}

internal class ElementBinding(
  val keys: String,
  val does: String,
)

internal val ELEMENT_BINDINGS: List<ElementBinding> =
  listOf(
    ElementBinding(
      "Arrows",
      "Move ${percent(ComposedOverlayDefaults.NUDGE)}, Shift ${percent(ComposedOverlayDefaults.COARSE_NUDGE)}",
    ),
    ElementBinding("+ -", "Size by ${percent(ComposedOverlayDefaults.WHEEL_STEP - 1f)}"),
    ElementBinding(
      "[ ]",
      "Turn ${degrees(
        ComposedOverlayDefaults.KEY_TURN_STEP,
      )}, Shift ${degrees(ComposedOverlayDefaults.COARSE_KEY_TURN_STEP)}",
    ),
    ElementBinding("Wheel", "Size by ${percent(ComposedOverlayDefaults.WHEEL_STEP - 1f)} a notch"),
    ElementBinding("Shift wheel", "Turn ${degrees(ComposedOverlayDefaults.TURN_STEP)} a notch"),
    ElementBinding("Corner handle", "Drag to size"),
    ElementBinding("Top handle", "Drag to turn"),
  )

internal fun shortcutOf(event: KeyEvent): StoryShortcut? {
  if (event.type != KeyEventType.KeyDown) return null
  val command = event.isCtrlPressed || event.isMetaPressed
  return when (event.key) {
    Key.Z -> {
      if (!command) {
        null
      } else if (event.isShiftPressed) {
        StoryShortcut.Redo
      } else {
        StoryShortcut.Undo
      }
    }
    Key.T -> {
      StoryShortcut.Text.takeUnless { command }
    }
    Key.S -> {
      StoryShortcut.Stickers.takeUnless { command }
    }
    Key.D -> {
      StoryShortcut.Draw.takeUnless { command }
    }
    Key.Delete, Key.Backspace -> {
      StoryShortcut.Delete
    }
    Key.Escape -> {
      StoryShortcut.Escape
    }
    Key.Comma -> {
      StoryShortcut.PreviousLook
    }
    Key.Period -> {
      StoryShortcut.NextLook
    }
    Key.Spacebar -> {
      StoryShortcut.Play
    }
    else -> {
      null
    }
  }
}

internal fun StoryEditor.perform(
  shortcut: StoryShortcut,
  togglePlay: () -> Unit,
): Boolean {
  if (shortcut == StoryShortcut.Escape) {
    when (tool) {
      StoryTool.None -> story.select(null)
      StoryTool.Text -> closeText()
      StoryTool.Draw -> closeDraw()
      else -> tool = StoryTool.None
    }
    return true
  }
  if (tool != StoryTool.None) return false
  when (shortcut) {
    StoryShortcut.Text -> openText()
    StoryShortcut.Stickers -> tool = StoryTool.Stickers
    StoryShortcut.Draw -> openDraw()
    StoryShortcut.Delete -> story.selectedId?.let(story::remove) ?: return false
    StoryShortcut.Undo -> story.undo()
    StoryShortcut.Redo -> story.redo()
    StoryShortcut.PreviousLook -> story.look(story.look.previous())
    StoryShortcut.NextLook -> story.look(story.look.next())
    StoryShortcut.Play -> togglePlay()
    StoryShortcut.Escape -> Unit
  }
  return true
}

internal fun Modifier.storyKeys(
  editor: StoryEditor,
  togglePlay: () -> Unit,
): Modifier = onKeyEvent { event -> shortcutOf(event)?.let { editor.perform(it, togglePlay) } ?: false }

private fun percent(share: Float): String {
  val tenths = (share * PERCENT * TENTHS).roundToInt()
  return if (tenths % TENTHS == 0) "${tenths / TENTHS}%" else "${tenths / TENTHS}.${tenths % TENTHS}%"
}

private fun degrees(turn: Float): String = "${turn.roundToInt()}°"

private const val PERCENT = 100
private const val TENTHS = 10
