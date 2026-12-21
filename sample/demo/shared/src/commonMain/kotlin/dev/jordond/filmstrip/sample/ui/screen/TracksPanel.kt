package dev.jordond.filmstrip.sample.ui.screen

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import dev.jordond.filmstrip.filekit.compose.rememberMediaPickerLauncher
import dev.jordond.filmstrip.sample.ClipEdit
import dev.jordond.filmstrip.sample.SampleAppState
import dev.jordond.filmstrip.sample.TrackEdit
import dev.jordond.filmstrip.sample.TrackId
import dev.jordond.filmstrip.sample.TrackKind
import dev.jordond.filmstrip.sample.clipsDuration
import dev.jordond.filmstrip.sample.layerPresets
import dev.jordond.filmstrip.sample.samplePresets
import dev.jordond.filmstrip.sample.ui.Chip
import dev.jordond.filmstrip.sample.ui.SliderRow
import dev.jordond.filmstrip.sample.ui.SwitchRow
import dev.jordond.filmstrip.sample.ui.asClock
import dev.jordond.filmstrip.sample.ui.formatPercent
import io.github.vinceglb.filekit.name

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun TracksPanel(state: SampleAppState) {
  var target by remember { mutableStateOf<TrackId?>(null) }
  var kind by remember { mutableStateOf(TrackKind.AudioBed) }
  val picker =
    rememberMediaPickerLauncher(
      onError = { state.onPickFailed(it.message) },
      onResult = { picked ->
        val source = picked?.source
        if (source != null) {
          val label = picked.file.name
          val track = state.sequence.tracks.firstOrNull { it.id == target }
          if (track != null) state.addToTrack(track, source, label) else state.addTrack(source, label, kind = kind)
        }
      },
    )

  ToolSection("Add a track") {
    Note(
      "An audio bed plays under the edit, like music or a voice over. A video layer draws over it inside a rect, " +
        "and the tracks paint in the order listed here",
    )
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
      Chip(
        label = "Audio from a file",
        selected = false,
        role = Role.Button,
        onClick = {
          target = null
          kind = TrackKind.AudioBed
          picker.launch()
        },
      )
      Chip(
        label = "Video layer from a file",
        selected = false,
        role = Role.Button,
        onClick = {
          target = null
          kind = TrackKind.VideoLayer
          picker.launch()
        },
      )
      samplePresets.forEach { preset ->
        Chip(
          label = "Music: ${preset.name}",
          selected = false,
          enabled = state.loadingPreset == null,
          role = Role.Button,
          onClick = { state.addMusic(preset) },
        )
      }
    }
    state.pickFailure?.let {
      Text(
        it,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.error,
      )
    }
  }

  state.sequence.tracks.forEach { track ->
    TrackSection(
      state = state,
      track = track,
      onAddClip = {
        target = track.id
        picker.launch()
      },
    )
  }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TrackSection(
  state: SampleAppState,
  track: TrackEdit,
  onAddClip: () -> Unit,
) {
  ToolSection(track.label) {
    track.clips.forEach { clip ->
      Note(clip.line())
      if (track.kind == TrackKind.VideoLayer && clip.failure == null) TransitionSection(state, clip, track)
    }

    SliderRow(
      label = "Starts at",
      value = track.startSeconds,
      valueLabel = secondsLabel(track.startSeconds),
      range = 0f..(state.sequence.clipsDuration.inWholeMilliseconds / 1000f).coerceAtLeast(MIN_START_RANGE),
      onValueChange = {
        track.startSeconds = it
        state.onEditChanged()
      },
      onReset = {
        track.startSeconds = 0f
        state.onEditChanged()
      },
    )
    SwitchRow(
      label = "Loop",
      supporting = "Repeats until the edit ends, and adds nothing to its length",
      checked = track.looping,
      onCheckedChange = {
        track.looping = it
        state.onEditChanged()
      },
    )
    SliderRow(
      label = "Fade in",
      value = track.fadeInSeconds,
      valueLabel = secondsLabel(track.fadeInSeconds),
      range = 0f..MAX_TRACK_FADE,
      onValueChange = {
        track.fadeInSeconds = it
        state.onEditChanged()
      },
    )
    SliderRow(
      label = "Fade out",
      value = track.fadeOutSeconds,
      valueLabel = secondsLabel(track.fadeOutSeconds),
      range = 0f..MAX_TRACK_FADE,
      onValueChange = {
        track.fadeOutSeconds = it
        state.onEditChanged()
      },
    )
    SliderRow(
      label = "Level",
      value = track.gain,
      valueLabel = formatPercent(track.gain),
      range = 0f..MAX_TRACK_GAIN,
      onValueChange = {
        track.gain = it
        state.onEditChanged()
      },
      onReset = {
        track.gain = 1f
        state.onEditChanged()
      },
    )
    if (track.kind == TrackKind.VideoLayer) LayerControls(state, track)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
      Chip(label = "Add a file", selected = false, role = Role.Button, onClick = onAddClip)
      Chip(label = "Move up", selected = false, role = Role.Button, onClick = { state.moveTrack(track.id, -1) })
      Chip(label = "Move down", selected = false, role = Role.Button, onClick = { state.moveTrack(track.id, 1) })
      Chip(label = "Remove", selected = false, role = Role.Button, onClick = { state.removeTrack(track.id) })
    }
  }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun LayerControls(
  state: SampleAppState,
  track: TrackEdit,
) {
  FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
    layerPresets.forEach { preset ->
      Chip(
        label = preset.name,
        selected = track.rect == preset.rect,
        role = Role.Button,
        onClick = {
          track.place(preset.rect)
          state.onEditChanged()
        },
      )
    }
  }
  SliderRow(
    label = "Left",
    value = track.rectX,
    valueLabel = formatPercent(track.rectX),
    range = 0f..MAX_LAYER_ORIGIN,
    onValueChange = {
      track.rectX = it
      state.onEditChanged()
    },
  )
  SliderRow(
    label = "Top",
    value = track.rectY,
    valueLabel = formatPercent(track.rectY),
    range = 0f..MAX_LAYER_ORIGIN,
    onValueChange = {
      track.rectY = it
      state.onEditChanged()
    },
  )
  SliderRow(
    label = "Width",
    value = track.rectWidth,
    valueLabel = formatPercent(track.rectWidth),
    range = MIN_LAYER_EXTENT..1f,
    onValueChange = {
      track.rectWidth = it
      state.onEditChanged()
    },
  )
  SliderRow(
    label = "Height",
    value = track.rectHeight,
    valueLabel = formatPercent(track.rectHeight),
    range = MIN_LAYER_EXTENT..1f,
    onValueChange = {
      track.rectHeight = it
      state.onEditChanged()
    },
  )
  SliderRow(
    label = "Opacity",
    value = track.opacity,
    valueLabel = formatPercent(track.opacity),
    range = 0f..1f,
    onValueChange = {
      track.opacity = it
      state.onEditChanged()
    },
    onReset = {
      track.opacity = 1f
      state.onEditChanged()
    },
  )
}

private fun ClipEdit.line(): String =
  when {
    failure != null -> "$label could not be read: $failure"
    probing -> "$label, reading"
    else -> "$label, ${duration?.asClock().orEmpty()}"
  }

private const val MIN_START_RANGE = 1f
private const val MAX_TRACK_FADE = 5f
private const val MAX_TRACK_GAIN = 2f
private const val MIN_LAYER_EXTENT = 0.05f
private const val MAX_LAYER_ORIGIN = 1f - MIN_LAYER_EXTENT
