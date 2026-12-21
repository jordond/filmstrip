package dev.jordond.filmstrip.sample

import androidx.navigation3.runtime.NavKey

public sealed interface SampleRoute : NavKey {
  public data object Start : SampleRoute

  public data object Editor : SampleRoute

  public data object Export : SampleRoute

  public data object Capabilities : SampleRoute

  public data object Result : SampleRoute

  public data object Diagnostics : SampleRoute
}
