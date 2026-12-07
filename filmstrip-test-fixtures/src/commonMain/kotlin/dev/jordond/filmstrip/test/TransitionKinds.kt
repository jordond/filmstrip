package dev.jordond.filmstrip.test

import dev.jordond.filmstrip.edit.TransitionEdge
import dev.jordond.filmstrip.edit.TransitionKind

public val everyTransitionKind: List<TransitionKind> =
  listOf(TransitionKind.Dissolve, TransitionKind.FadeThrough()) +
    TransitionEdge.entries.flatMap { edge ->
      listOf(TransitionKind.Wipe(edge), TransitionKind.Slide(edge), TransitionKind.Push(edge))
    }
