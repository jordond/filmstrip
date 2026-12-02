package dev.jordond.filmstrip.sample

import androidx.compose.ui.window.ComposeUIViewController
import platform.UIKit.UIViewController

public fun mainViewController(): UIViewController = ComposeUIViewController { App(state) }

private val state: SampleAppState by lazy { createSampleAppState() }
