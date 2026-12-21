package dev.jordond.filmstrip

/**
 * Marks an interface that filmstrip implements and a consumer only calls.
 *
 * Implementing one needs an opt-in, because filmstrip adds members to these interfaces in any release. A test uses
 * `FakeFilmstrip` or `FakeVideoPlayer` from `filmstrip-testing` instead.
 */
@Target(AnnotationTarget.CLASS)
@Retention(AnnotationRetention.BINARY)
@RequiresOptIn(
  message =
    "filmstrip implements this and adds members to it in any release. Use FakeFilmstrip or FakeVideoPlayer " +
      "from filmstrip-testing in a test. Opting in accepts that an update can break this implementation.",
  level = RequiresOptIn.Level.ERROR,
)
public annotation class FilmstripImplementation
