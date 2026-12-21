package dev.jordond.filmstrip.test

import platform.Foundation.NSProcessInfo

public fun isSimulator(): Boolean = NSProcessInfo.processInfo.environment[SIMULATOR_DEVICE_NAME] != null

private const val SIMULATOR_DEVICE_NAME = "SIMULATOR_DEVICE_NAME"
