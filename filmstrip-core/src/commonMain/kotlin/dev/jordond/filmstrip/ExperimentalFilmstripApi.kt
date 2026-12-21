package dev.jordond.filmstrip

/**
 * Marks an API that is published but not yet settled.
 *
 * Either its shape is still moving, or the platform machinery underneath it is. Anything it marks can change or be
 * removed in a minor release.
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
  message = "This API is not settled. It can change or be removed in a minor release.",
  level = RequiresOptIn.Level.ERROR,
)
public annotation class ExperimentalFilmstripApi
