package dev.jordond.filmstrip.sample.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

public class ScreenInsets(
  public val top: Dp = 0.dp,
  public val side: Dp = 0.dp,
  public val bottom: Dp = 0.dp,
  public val showsSet: Boolean = true,
)

public val LocalScreenInsets: ProvidableCompositionLocal<ScreenInsets> = staticCompositionLocalOf { ScreenInsets() }

public fun isTubeEmbed(search: String): Boolean = search.removePrefix("?").split('&').any { it == "embed=tv" }

@Composable
public fun InsideTube(content: @Composable () -> Unit) {
  val insets = if (isCompactWidth()) TubeCompact else TubeWide
  CompositionLocalProvider(LocalScreenInsets provides insets, content = content)
}

private val TubeWide = ScreenInsets(top = 6.dp, side = 48.dp, bottom = 28.dp, showsSet = false)
private val TubeCompact = ScreenInsets(top = 4.dp, side = 8.dp, bottom = 8.dp, showsSet = false)
