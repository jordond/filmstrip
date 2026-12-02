package dev.jordond.filmstrip.sample.stories

import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.compositionOf
import dev.jordond.filmstrip.effects.geometry.crop
import dev.jordond.filmstrip.geometry.AspectRatio
import dev.jordond.filmstrip.geometry.Fit
import dev.jordond.filmstrip.media.MediaSource

internal fun storyComposition(
  source: MediaSource,
  look: StoryLook,
): Composition =
  compositionOf {
    clip(source) { effects { crop(STORY_ASPECT, Fit.Crop) } }
    addEffects(look.effects)
  }

internal val STORY_ASPECT: AspectRatio = AspectRatio(9, 16)

internal const val STORY_MAX_HEIGHT: Int = 1920
