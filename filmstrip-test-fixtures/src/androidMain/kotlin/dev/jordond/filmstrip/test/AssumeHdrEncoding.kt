package dev.jordond.filmstrip.test

import dev.jordond.filmstrip.Filmstrip
import org.junit.Assume.assumeTrue

public suspend fun Filmstrip.assumeEncodesHdr() {
  assumeTrue("this device advertises no HDR encoder", encodesHdr())
}
