package dev.jordond.filmstrip.effects.filters

internal fun FloatArray.toDoubles(): DoubleArray = DoubleArray(size) { this[it].toDouble() }
