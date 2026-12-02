package dev.jordond.filmstrip.sample

import io.github.vinceglb.filekit.PlatformFile

public expect suspend fun writeDiagnostics(report: DiagnosticsReport): PlatformFile?
