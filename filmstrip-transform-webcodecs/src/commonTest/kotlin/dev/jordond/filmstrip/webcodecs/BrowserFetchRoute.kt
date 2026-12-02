package dev.jordond.filmstrip.webcodecs

internal expect fun routeFetch(
  uri: String,
  dataUri: String,
)

internal expect fun fetchesOf(uri: String): Int

internal expect fun delayNextFetch(
  uri: String,
  millis: Int,
)

internal expect fun dropFetch(uri: String)

internal expect fun fetchCacheOf(uri: String): String
