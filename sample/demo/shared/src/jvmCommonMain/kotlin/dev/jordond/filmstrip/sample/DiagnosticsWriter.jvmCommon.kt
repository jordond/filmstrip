package dev.jordond.filmstrip.sample

import io.github.vinceglb.filekit.PlatformFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

public actual suspend fun writeDiagnostics(report: DiagnosticsReport): PlatformFile? =
  withContext(Dispatchers.IO) {
    val directory = File(System.getProperty("java.io.tmpdir"), REPORT_DIRECTORY).apply { mkdirs() }
    val markdown = File(directory, "$REPORT_NAME.md")

    markdown.writeText(report.markdown)
    File(directory, "$REPORT_NAME.json").writeText(report.json)

    PlatformFile(markdown)
  }

private const val REPORT_DIRECTORY = "filmstrip-diagnostics"
private const val REPORT_NAME = "filmstrip-report"
