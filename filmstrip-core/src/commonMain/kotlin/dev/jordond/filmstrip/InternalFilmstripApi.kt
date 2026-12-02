package dev.jordond.filmstrip

/**
 * Marks the annotated element as internal to filmstrip.
 *
 * It is not meant to be used outside the filmstrip modules, and it is excluded from the ABI dump, so
 * anything it marks can change or disappear in any release. It only works when every filmstrip artifact on the
 * classpath is the same version.
 */
@Target(
  allowedTargets = [
    AnnotationTarget.CLASS,
    AnnotationTarget.CONSTRUCTOR,
    AnnotationTarget.PROPERTY,
    AnnotationTarget.FUNCTION,
    AnnotationTarget.TYPEALIAS,
  ],
)
@RequiresOptIn(
  message =
    "This declaration is internal to filmstrip. It can change or disappear in any release, and it only " +
      "works when every filmstrip artifact on the classpath is the same version.",
  level = RequiresOptIn.Level.ERROR,
)
public annotation class InternalFilmstripApi
