package dev.jordond.filmstrip.sample.stories

internal enum class StoryToolButton(
  val label: String,
  val title: String,
  val shortcut: StoryShortcut? = null,
) {
  ChangeClip("Change clip", "Clip"),
  Undo("Undo", "Undo", StoryShortcut.Undo),
  Redo("Redo", "Redo", StoryShortcut.Redo),
  Text("Aa", "Text", StoryShortcut.Text),
  Stickers("Stickers", "Stickers", StoryShortcut.Stickers),
  Draw("Draw", "Draw", StoryShortcut.Draw),
  Share("Share", "Share"),
}

internal fun StoryEditor.allows(button: StoryToolButton): Boolean =
  when (button) {
    StoryToolButton.Undo -> story.canUndo
    StoryToolButton.Redo -> story.canRedo
    else -> true
  }

internal fun StoryEditor.press(button: StoryToolButton) {
  when (button) {
    StoryToolButton.ChangeClip -> open(null)
    StoryToolButton.Undo -> story.undo()
    StoryToolButton.Redo -> story.redo()
    StoryToolButton.Text -> openText()
    StoryToolButton.Stickers -> tool = StoryTool.Stickers
    StoryToolButton.Draw -> openDraw()
    StoryToolButton.Share -> openExport()
  }
}
