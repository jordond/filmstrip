package dev.jordond.filmstrip.sample.stories.ui

import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.player.VideoPlayer
import dev.jordond.filmstrip.sample.stories.StoryClock
import dev.jordond.filmstrip.sample.stories.StoryExport
import dev.jordond.filmstrip.still.FrameRenderer

internal class StoryPreview(
  val player: VideoPlayer,
  val clock: StoryClock,
  val renderer: FrameRenderer,
  val composition: Composition,
  val export: StoryExport,
) {
  fun togglePlay() {
    if (player.state.value.playWhenReady) player.pause() else player.play()
  }
}
