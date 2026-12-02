package dev.jordond.filmstrip.sample.ui.nav

import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.navigation3.runtime.NavEntry
import androidx.navigation3.runtime.NavMetadataKey
import androidx.navigation3.runtime.get
import androidx.navigation3.runtime.metadata
import androidx.navigation3.scene.OverlayScene
import androidx.navigation3.scene.Scene
import androidx.navigation3.scene.SceneStrategy
import androidx.navigation3.scene.SceneStrategyScope
import dev.jordond.filmstrip.sample.ui.Tokens
import dev.jordond.filmstrip.sample.ui.nav.BottomSheetSceneStrategy.Companion.sheet

public class BottomSheetSceneStrategy<T : Any> : SceneStrategy<T> {
  override fun SceneStrategyScope<T>.calculateScene(entries: List<NavEntry<T>>): Scene<T>? {
    val entry = entries.lastOrNull() ?: return null
    val properties = entry.metadata[SheetKey] ?: return null
    return BottomSheetScene(
      key = entry.contentKey,
      entry = entry,
      previousEntries = entries.dropLast(1),
      overlaidEntries = entries.dropLast(1),
      properties = properties,
      onBack = onBack,
    )
  }

  public companion object {
    private object SheetKey : NavMetadataKey<SheetProperties>

    public fun sheet(properties: SheetProperties = SheetProperties()): Map<String, Any> =
      metadata { put(SheetKey, properties) }
  }
}

public class SheetProperties(
  public val skipPartiallyExpanded: Boolean = true,
  public val dismissOnBack: Boolean = true,
  public val container: Color? = null,
)

@OptIn(ExperimentalMaterial3Api::class)
private class BottomSheetScene<T : Any>(
  override val key: Any,
  private val entry: NavEntry<T>,
  override val previousEntries: List<NavEntry<T>>,
  override val overlaidEntries: List<NavEntry<T>>,
  private val properties: SheetProperties,
  private val onBack: () -> Unit,
) : OverlayScene<T> {
  override val entries: List<NavEntry<T>> = listOf(entry)

  override val content: @Composable () -> Unit = {
    ModalBottomSheet(
      onDismissRequest = { if (properties.dismissOnBack) onBack() },
      sheetState =
        rememberModalBottomSheetState(
          skipPartiallyExpanded = properties.skipPartiallyExpanded,
          confirmValueChange = { properties.dismissOnBack },
        ),
      shape = RectangleShape,
      containerColor = properties.container ?: MaterialTheme.colorScheme.surface,
      contentColor = MaterialTheme.colorScheme.onSurface,
      scrimColor = Tokens.backdrop,
      dragHandle = null,
    ) {
      entry.Content()
    }
  }
}
