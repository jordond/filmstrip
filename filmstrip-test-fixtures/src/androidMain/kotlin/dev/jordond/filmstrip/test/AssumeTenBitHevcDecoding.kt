package dev.jordond.filmstrip.test

import org.junit.Assume.assumeTrue

public fun assumeDecodesTenBitHevc() {
  assumeTrue("this device has no ten-bit HEVC decoder", decodesTenBitHevc())
}
