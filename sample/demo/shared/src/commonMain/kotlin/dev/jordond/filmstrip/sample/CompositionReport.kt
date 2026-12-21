package dev.jordond.filmstrip.sample

import dev.jordond.filmstrip.ExperimentalFilmstripApi
import dev.jordond.filmstrip.edit.AudioLevel
import dev.jordond.filmstrip.edit.Clip
import dev.jordond.filmstrip.edit.ClipSpeed
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.LayerPlacement
import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.edit.Track
import dev.jordond.filmstrip.edit.Transition
import dev.jordond.filmstrip.edit.TransitionEdge
import dev.jordond.filmstrip.edit.TransitionKind
import dev.jordond.filmstrip.effect.EffectSpec
import dev.jordond.filmstrip.effects.filters.tape.TapeLook
import dev.jordond.filmstrip.sample.ui.asClock
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlin.time.Duration

internal fun Composition.asJson(): JsonObject =
  buildJsonObject {
    putJsonArray("tracks") { tracks.forEach { add(it.asJson()) } }
    putEffects(effects)
    putJsonArray("audioEffects") { audioEffects.forEach { add(it.id.value) } }
    put("durationMs", duration?.inWholeMilliseconds)
  }

internal fun Composition.effectLabels(): List<String> = allEffects().map { it.reported() }

internal fun Composition.allEffects(): List<EffectSpec> =
  effects + tracks.flatMap { track -> track.effects + track.clips.flatMap { it.effects } }

private fun JsonObjectBuilder.putEffects(effects: List<EffectSpec>) {
  putJsonArray("effects") { effects.forEach { add(it.id.value) } }
  effects.filterIsInstance<TapeLook>().firstOrNull()?.let { put("motionBlur", it.motionBlur) }
}

private fun EffectSpec.reported(): String = if (this is TapeLook) "${id.value} (motion blur $motionBlur)" else id.value

internal fun Composition.trackLines(): List<String> =
  tracks.flatMapIndexed { index, track ->
    val heading =
      listOfNotNull(
        "Track ${index + 1} (${track.content})",
        track.start.takeIf { it > Duration.ZERO }?.let { "from $it" },
        "looping".takeIf { track.looping },
        track.fadeIn.fade("in"),
        track.fadeOut.fade("out"),
        track.audio.summary(),
        track.placement?.summary(),
      ).joinToString(", ")

    listOf("* $heading") + track.clips.map { "    * ${it.summary()}" }
  }

private fun Track.asJson(): JsonObject =
  buildJsonObject {
    put("content", content.toString())
    put("startMs", start.inWholeMilliseconds)
    put("looping", looping)
    put("fadeInMs", fadeIn.inWholeMilliseconds)
    put("fadeOutMs", fadeOut.inWholeMilliseconds)
    put("level", audio.asJson())
    put("placement", placement?.asJson() ?: JsonNull)
    put("durationMs", duration?.inWholeMilliseconds)
    putEffects(effects)
    putJsonArray("audioEffects") { audioEffects.forEach { add(it.id.value) } }
    putJsonArray("clips") { clips.forEach { add(it.asJson()) } }
  }

private fun LayerPlacement.asJson(): JsonObject =
  buildJsonObject {
    put("left", rect.left)
    put("top", rect.top)
    put("right", rect.right)
    put("bottom", rect.bottom)
    put("opacity", opacity)
  }

private fun LayerPlacement.summary(): String =
  "layer in ${rect.left}, ${rect.top} to ${rect.right}, ${rect.bottom} at opacity $opacity"

private fun Clip.asJson(): JsonObject =
  buildJsonObject {
    put("source", source.redactedName())
    put("trim", trim?.asJson() ?: JsonNull)
    put("snapWithinMs", snapWithin.inWholeMilliseconds)
    when (val pace = speed) {
      is ClipSpeed.Constant -> {
        put("speed", pace.factor)
      }
      is ClipSpeed.Ramp -> {
        putJsonArray("speed") {
          pace.points.forEach { point ->
            add(
              buildJsonObject {
                put("atMs", point.at.inWholeMilliseconds)
                put("factor", point.factor)
                put("easing", point.easing.name)
              },
            )
          }
        }
      }
    }
    put("fadeInMs", fadeIn.inWholeMilliseconds)
    put("fadeOutMs", fadeOut.inWholeMilliseconds)
    put("transitionIn", transitionIn?.asJson() ?: JsonNull)
    put("transitionOut", transitionOut?.asJson() ?: JsonNull)
    put("level", audio.asJson())
    put("audioTrack", audioTrack?.value)
    put("durationMs", duration?.inWholeMilliseconds)
    putEffects(effects)
    putJsonArray("audioEffects") { audioEffects.forEach { add(it.id.value) } }
  }

private fun TimeRange.asJson(): JsonObject =
  buildJsonObject {
    put("startMs", start.inWholeMilliseconds)
    put("endMs", endExclusive?.inWholeMilliseconds)
  }

private fun AudioLevel.asJson(): JsonElement =
  buildJsonObject {
    when (val level = this@asJson) {
      AudioLevel.Inherit -> {
        put("kind", "Inherit")
      }
      AudioLevel.Mute -> {
        put("kind", "Mute")
      }
      is AudioLevel.Volume -> {
        put("kind", "Volume")
        put("gain", level.gain)
      }
      is AudioLevel.Envelope -> {
        put("kind", "Envelope")
        putJsonArray("points") {
          level.points.forEach { point ->
            add(
              buildJsonObject {
                put("atMs", point.at.inWholeMilliseconds)
                put("gain", point.gain)
                put("from", point.from.name)
              },
            )
          }
        }
      }
    }
  }

private fun Clip.summary(): String =
  listOfNotNull(
    source.redactedName(),
    trim?.summary(),
    when (val pace = speed) {
      is ClipSpeed.Constant -> {
        pace.factor.takeIf { it != 1.0 }?.let { "${it.toString().removeSuffix(".0")}x" }
      }
      is ClipSpeed.Ramp -> {
        pace.points.joinToString(" to ", prefix = "ramp ") {
          "${it.factor.toString().removeSuffix(".0")}x"
        }
      }
    },
    fadeIn.fade("in"),
    fadeOut.fade("out"),
    transitionIn?.summary("in"),
    transitionOut?.summary("out"),
    audio.summary(),
    effects.takeIf { it.isNotEmpty() }?.joinToString(", ", prefix = "effects ") { it.reported() },
  ).joinToString(", ")

private fun TimeRange.summary(): String = "${start.asClock()} to ${endExclusive?.asClock() ?: "the end"}"

private fun Duration.fade(end: String): String? = takeIf { it > Duration.ZERO }?.let { "fade $end $it" }

private fun AudioLevel.summary(): String? =
  when (this) {
    AudioLevel.Inherit -> null
    AudioLevel.Mute -> "muted"
    is AudioLevel.Volume -> "volume $gain"
    is AudioLevel.Envelope -> "envelope of ${points.size} points"
  }

@OptIn(ExperimentalFilmstripApi::class)
private fun Transition.asJson(): JsonObject =
  buildJsonObject {
    put("kind", kind.label())
    put("edge", kind.edge()?.name)
    put("durationMs", duration.inWholeMilliseconds)
    put("audio", audio.name)
  }

@OptIn(ExperimentalFilmstripApi::class)
private fun Transition.summary(end: String): String =
  when (val edge = kind.edge()) {
    null -> "${kind.label()} $end $duration"
    else -> "${kind.label()} from ${edge.name} $end $duration"
  }

@OptIn(ExperimentalFilmstripApi::class)
private fun TransitionKind.label(): String =
  when (this) {
    TransitionKind.Dissolve -> "Dissolve"
    is TransitionKind.FadeThrough -> "FadeThrough"
    is TransitionKind.Wipe -> "Wipe"
    is TransitionKind.Slide -> "Slide"
    is TransitionKind.Push -> "Push"
    else -> toString()
  }

@OptIn(ExperimentalFilmstripApi::class)
internal fun TransitionKind.edge(): TransitionEdge? =
  when (this) {
    TransitionKind.Dissolve -> null
    is TransitionKind.FadeThrough -> null
    is TransitionKind.Wipe -> from
    is TransitionKind.Slide -> from
    is TransitionKind.Push -> from
    else -> null
  }
