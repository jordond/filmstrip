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
import dev.jordond.filmstrip.sample.ui.Tokens

@Composable
internal fun LayersPlayground(
  filmstrip: Filmstrip,
  copy: (String) -> Unit,
) {
  var settings by remember { mutableStateOf(LayerSettings()) }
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
    StatusLine(compare = false, "2 TRACKS", layerSummary(settings))
    Picture(filmstrip, clips) { (primary, layer) -> layersEdit(primary, layer, settings) }
    tearsOfSteel.attribution?.let { credit ->
      Text("${tearsOfSteel.name} · $credit", style = MaterialTheme.typography.bodySmall, color = Tokens.muted)
    }
    Group("RECT", "where the layer sits in the frame") {
      ChipRow {
        LayerSpot.entries.forEach { spot ->
          Chip(spot.label, settings.spot == spot) { settings = settings.copy(spot = spot) }
        }
      }
    }
    Group("OPACITY") {
      ChipRow {
        LAYER_OPACITIES.forEach { opacity ->
          Chip("${(opacity * PERCENT).toInt()}%", settings.opacity == opacity) {
            settings = settings.copy(opacity = opacity)
          }
        }
      }
    }
    Group("STARTS AT") {
      ChipRow {
        LAYER_STARTS.forEach { start ->
          Chip(durationLabel(start), settings.start == start) { settings = settings.copy(start = start) }
        }
      }
    }
    CodePanel(layersCode(settings), copy)
  }
}

private const val PERCENT = 100
