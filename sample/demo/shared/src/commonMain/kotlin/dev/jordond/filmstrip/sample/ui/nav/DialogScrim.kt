package dev.jordond.filmstrip.sample.ui.nav

import androidx.compose.runtime.Composable
import androidx.compose.ui.window.DialogProperties

internal expect fun overlayDialogProperties(dismissible: Boolean): DialogProperties

@Composable
internal expect fun DialogScrim()
