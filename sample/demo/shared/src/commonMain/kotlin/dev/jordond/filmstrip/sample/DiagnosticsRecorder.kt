package dev.jordond.filmstrip.sample

import androidx.compose.runtime.Stable
import androidx.compose.runtime.mutableStateListOf
import dev.jordond.filmstrip.diagnostics.DiagnosticListener
import kotlin.time.Duration
import kotlin.time.TimeSource

public class SessionEvent(
  public val elapsed: Duration,
  public val label: String,
  public val detail: Map<String, String>,
)

@Stable
public class DiagnosticsRecorder(
  private val limit: Int = 250,
) {
  private val started = TimeSource.Monotonic.markNow()
  private val entries = mutableStateListOf<SessionEvent>()

  public val events: List<SessionEvent> get() = entries

  public fun record(
    label: String,
    detail: Map<String, String> = emptyMap(),
  ) {
    if (entries.size >= limit) entries.removeAt(0)
    entries.add(SessionEvent(started.elapsedNow(), label, detail))
  }

  public fun record(
    label: String,
    vararg detail: Pair<String, String>,
  ) {
    record(label, detail.toMap())
  }

  public fun clear() {
    entries.clear()
  }

  public fun asListener(): DiagnosticListener =
    DiagnosticListener { event ->
      record("${event.source}.${event.name}", event.detail)
    }
}
