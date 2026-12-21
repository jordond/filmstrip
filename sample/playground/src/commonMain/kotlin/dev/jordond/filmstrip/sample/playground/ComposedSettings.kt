package dev.jordond.filmstrip.sample.playground

import dev.jordond.filmstrip.compose.overlay.OverlayTransform
import dev.jordond.filmstrip.geometry.Anchor

internal enum class ComposedElement(
  val label: String,
  val variable: String,
) {
  Caption("CAPTION", "caption"),
  Badge("REC BADGE", "badge"),
}

internal data class ComposedSettings(
  val text: String = "Day one",
  val caption: OverlayTransform = DEFAULT_CAPTION,
  val badge: OverlayTransform = DEFAULT_BADGE,
  val selected: ComposedElement = ComposedElement.Caption,
  val baked: Boolean = false,
) {
  fun transformOf(element: ComposedElement): OverlayTransform =
    when (element) {
      ComposedElement.Caption -> caption
      ComposedElement.Badge -> badge
    }

  fun with(
    element: ComposedElement,
    transform: OverlayTransform,
  ): ComposedSettings =
    when (element) {
      ComposedElement.Caption -> copy(caption = transform)
      ComposedElement.Badge -> copy(badge = transform)
    }

  internal companion object {
    const val MAX_TEXT = 40
    val DEFAULT_CAPTION = OverlayTransform(center = Anchor(0.5f, 0.22f))
    val DEFAULT_BADGE = OverlayTransform(center = Anchor(0.84f, 0.8f), rotationDegrees = -8f)
  }
}

internal fun composedSummary(
  settings: ComposedSettings,
  mouse: Boolean,
): String =
  when {
    settings.baked -> "BAKED INTO THE EDIT"
    mouse -> "LIVE · DRAG · WHEEL · KEYS"
    else -> "LIVE · DRAG PINCH TURN"
  }

internal fun composedCode(settings: ComposedSettings): List<List<CodePart>> =
  buildList {
    ComposedElement.entries.forEach { element ->
      add(
        listOf(
          CodePart("var ${element.variable} by remember { mutableStateOf(", CodeKind.Frame),
          CodePart("OverlayTransform(", CodeKind.Call),
          CodePart(transformArguments(settings.transformOf(element)), CodeKind.Value),
          CodePart(")", CodeKind.Call),
          CodePart(") }", CodeKind.Frame),
        ),
      )
    }
    add(frame("val overlays = rememberComposedOverlayState()"))
    add(frame(""))
    add(frame("VideoStage(player, outputAspect, overlays = overlays) {"))
    ComposedElement.entries.forEach { element ->
      add(
        listOf(
          CodePart("  ComposedOverlay(", CodeKind.Call),
          CodePart(
            "${element.variable}, onTransformChange = { ${element.variable} = it }",
            CodeKind.Frame,
          ),
          CodePart(") { ", CodeKind.Call),
          CodePart(contentCode(element, settings), CodeKind.Value),
          CodePart(" }", CodeKind.Call),
        ),
      )
    }
    add(frame("}"))
    add(frame(""))
    add(listOf(CodePart("// On export, the stage bakes what it draws onto the frame the plan names", CodeKind.Comment)))
    add(
      listOf(
        CodePart("filmstrip.plan(", CodeKind.Call),
        CodePart("composition, spec, overlays", CodeKind.Frame),
        CodePart(")", CodeKind.Call),
      ),
    )
  }

private fun transformArguments(transform: OverlayTransform): String =
  buildList {
    add("Anchor(${floatLiteral(transform.center.x)}, ${floatLiteral(transform.center.y)})")
    if (roundToHundredths(transform.scale) != 1f) add("scale = ${floatLiteral(transform.scale)}")
    if (roundToHundredths(transform.rotationDegrees) != 0f) {
      add("rotationDegrees = ${floatLiteral(transform.rotationDegrees)}")
    }
  }.joinToString(", ")

private fun contentCode(
  element: ComposedElement,
  settings: ComposedSettings,
): String =
  when (element) {
    ComposedElement.Caption -> "Caption(\"${kotlinString(settings.text)}\")"
    ComposedElement.Badge -> "RecBadge()"
  }

private fun frame(text: String): List<CodePart> = listOf(CodePart(text, CodeKind.Frame))
