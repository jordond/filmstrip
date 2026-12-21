package dev.jordond.filmstrip.sample

import androidx.compose.runtime.remember
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState

fun main() =
  application {
    Window(
      onCloseRequest = ::exitApplication,
      title = "filmstrip",
      state = rememberWindowState(size = DpSize(1180.dp, 820.dp)),
    ) {
      App(remember { createSampleAppState() })
    }
  }
