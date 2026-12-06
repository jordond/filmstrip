package dev.jordond.filmstrip.sample.playground

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.jordond.filmstrip.Filmstrip
import dev.jordond.filmstrip.edit.TransitionEdge
import dev.jordond.filmstrip.sample.ui.Tokens

@Composable
internal fun TransitionsPlayground(
  filmstrip: Filmstrip,
  copy: (String) -> Unit,
) {
  var settings by remember { mutableStateOf(TransitionSettings()) }
  val clips = remember { listOf(beachClip, tearsOfSteel) }

  Column(
    modifier =
      Modifier
        .fillMaxSize()
        .background(Tokens.ground)
        .verticalScroll(rememberScrollState())
        .padding(16.dp),
    verticalArrangement = Arrangement.spacedBy(12.dp),
  ) {
    StatusLine(compare = false, "2 CLIPS", transitionSummary(settings))
    Picture(filmstrip, clips) { (first, second) -> transitionsEdit(first, second, settings) }
    tearsOfSteel.attribution?.let { credit ->
      Text("${tearsOfSteel.name} · $credit", style = MaterialTheme.typography.bodySmall, color = Tokens.muted)
    }
    Group("KIND") {
      ChipRow {
        TransitionChoice.entries.forEach { choice ->
          Chip(choice.label, settings.choice == choice) { settings = settings.copy(choice = choice) }
        }
      }
    }
    if (settings.choice.hasEdge) {
      Group("FROM", "the edge the next clip comes in from") {
        ChipRow {
          TransitionEdge.entries.forEach { edge ->
            Chip(edge.name.uppercase(), settings.edge == edge) { settings = settings.copy(edge = edge) }
          }
        }
      }
    }
    Group("LENGTH") {
      ChipRow {
        TRANSITION_DURATIONS.forEach { duration ->
          Chip(durationLabel(duration), settings.duration == duration) {
            settings = settings.copy(duration = duration)
          }
        }
      }
    }
    CodePanel(transitionsCode(settings), copy)
  }
}
