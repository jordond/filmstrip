package dev.jordond.filmstrip.player

import platform.Foundation.NSProcessInfo

@OptIn(ExperimentalMultiplatform::class)
@OptionalExpectation
internal expect annotation class IgnoreOnSimulator()

internal fun runsOnSimulator(): Boolean = NSProcessInfo.processInfo.environment["SIMULATOR_UDID"] != null
