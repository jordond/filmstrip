package dev.jordond.filmstrip

import android.content.Context

/**
 * Retains [context]'s application context for the whole process.
 *
 * For an app that disables App Startup, or a test running outside it. Call it once before building, then use
 * `Filmstrip { }` or `FilmstripBuilder()` as on every other platform. Every [Filmstrip] built afterwards sees the
 * installed context.
 *
 * @param context Any context. Its application context is what gets retained.
 */
public fun Filmstrip.Companion.installContext(context: Context) {
  FilmstripContext.install(context)
}
