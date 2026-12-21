package dev.jordond.filmstrip.test

/**
 * A JPEG XL picture and what its header says about it.
 *
 * @property name What the picture is, for a test's failure message.
 * @property width The width in texels the codestream stores.
 * @property height The height in texels the codestream stores.
 * @property bitDepth The bits a sample stores.
 * @property hex The file's bytes as hexadecimal.
 */
public class JxlPicture internal constructor(
  public val name: String,
  public val width: Int,
  public val height: Int,
  public val bitDepth: Int,
  private val hex: String,
) {
  /**
   * The picture's bytes.
   */
  public fun bytes(): ByteArray = hex.hex()
}

/**
 * JPEG XL pictures built with `cjxl`, small enough to hold in a test.
 */
public object JxlPictures {
  /**
   * A 16 by 2 ramp from black to white at 8 bits, lossless.
   */
  public val RAMP_8: JxlPicture =
    JxlPicture(
      "A 16 by 2 ramp from black to white at 8 bits",
      16,
      2,
      8,
      "ff0a08001e80480800010068004b188b15c209326f1d5d17080160feebafe82bfeef0000020000",
    )

  /**
   * A 16 by 2 ramp from black to white at 10 bits, lossless.
   */
  public val RAMP_10: JxlPicture =
    JxlPicture(
      "A 16 by 2 ramp from black to white at 10 bits",
      16,
      2,
      10,
      "ff0a08001ea0480800010070004b188b15c219326f1d745d200480f9bffe4be8afdcef3b0080000000",
    )

  /**
   * A 16 by 2 ramp from black to white at 12 bits, lossless.
   */
  public val RAMP_12: JxlPicture =
    JxlPicture(
      "A 16 by 2 ramp from black to white at 12 bits",
      16,
      2,
      12,
      "ff0a08001ec0480800010074004b188b15c229326f1dd075811000e6ffebff4a68bfd2fdfb0e00200000",
    )

  /**
   * A 16 by 2 ramp from black to white at 16 bits, lossless.
   */
  public val RAMP_16: JxlPicture =
    JxlPicture(
      "A 16 by 2 ramp from black to white at 16 bits",
      16,
      2,
      16,
      "0000000c4a584c200d0a870a00000014667479706a786c20000000006a786c20000000096a786c6c0a000000316a786c" +
        "63ff0a08001ee00712080001006c004b2835c63eac0a0a1252348822bc400800f9ffd7ff0f0700180000",
    )

  /**
   * An 8 by 4 picture, red left and blue right, whose codestream says orientation 6, so it displays 4 by 8.
   */
  public val ORIENTATION_6: JxlPicture =
    JxlPicture(
      "An 8 by 4 picture",
      8,
      4,
      8,
      "0000000c4a584c200d0a870a00000014667479706a786c20000000006a786c20000000136a786c7000000000ff0a1870" +
        "0bc404000000596a627264c070db008220082d0302406200a1468108000000c0f83f41280000004098e8c185ff570400" +
        "000020fcbf2014000000605cf4e0c3ff0bfc00406501000b0880e000104a464946000101000001000100000300000048" +
        "62726f62457869661b5d000004226f77ec4da6118a49d1f6854e0e587f381cb0b5d6024c30cb73984714d935a3c9e46e" +
        "77c24175484b2ea2403f37ea7bfed85726758e06000000b96a786c7080000001400010009c02086008600860feff0e80" +
        "b029000085c6c66e000000050000f0030000000000000010b02451641c3b21cd1d0620a4c00a14e7e818a36230e32e1e" +
        "03484230b1052280d00150dd037002881974ac00b8a85884fb1619363e0dbc0f631237301284ded9946ad372157390c1" +
        "c5be2f91d9f5d1fdcdcd041101000000000050488115883136068331488d314692313818a30a810200a246280eeaa1f3" +
        "00c978366fff611fc42c309301",
    )

  /**
   * An 8 by 4 picture, red left and blue right, whose codestream says orientation 5, so it displays 4 by 8.
   */
  public val ORIENTATION_5: JxlPicture =
    JxlPicture(
      "An 8 by 4 picture",
      8,
      4,
      8,
      "0000000c4a584c200d0a870a00000014667479706a786c20000000006a786c20000000136a786c7000000000ff0a1870" +
        "09c404000000596a627264c070db008220082d0302406200a1468108000000c0f83f41280000004098e8c185ff570400" +
        "000020fcbf2014000000605cf4e0c3ff0bfc00406501000b0880e000104a464946000101000001000100000300000048" +
        "62726f62457869661b5d000004c46ddb8f60d6a6a188290a2feae4f4a07a383c6bde5a800966390faf52948d31a3a9e2" +
        "ceee340769c8c44222fbb9effa9e3ff6c5a4d6d1000000b96a786c7080000001400010009c02086008600860feff0e80" +
        "b029000085c6c66e000000050000f0030000000000000010b02451641c3b21cd1d0620a4c00a14e7e818a36230e32e1e" +
        "03484230b1052280d00150dd037002881974ac00b8a85884fb1619363e0dbc0f631237301284ded9946ad372157390c1" +
        "c5be2f91d9f5d1fdcdcd041101000000000050488115883136068331488d314692313818a30a810200a246280eeaa1f3" +
        "00c978366fff611fc42c309301",
    )

  /**
   * A flat 16 by 16 picture of the sRGB color 193, 63, 32 tagged sRGB.
   */
  public val SRGB: JxlPicture =
    JxlPicture(
      "A flat 16 by 16 picture of the sRGB color 193",
      16,
      16,
      8,
      "ff0a434024080001006c004b188b1500d48831ceccc439800838c6c8e09735773b381a6b0f01",
    )

  /**
   * A flat 16 by 16 picture whose codes 193, 63, 32 are Display P3.
   */
  public val DISPLAY_P3: JxlPicture =
    JxlPicture(
      "A flat 16 by 16 picture whose codes 193",
      16,
      16,
      8,
      "ff0a434040263702080001006c004b188b1500d48831ceccc439800838c6c8e09735773b381a6b0f01",
    )

  /**
   * An 8 by 4 picture, red left and blue right, carrying a DCI P3 ICC profile.
   */
  public val ICC_TAGGED: JxlPicture =
    JxlPicture(
      "An 8 by 4 picture",
      8,
      4,
      8,
      "ff0a187010c2358319348c0e9b0a7070804c6ee7146c5bc0ab655dfed9155afe842a21d0edecb2f0f3411f9fb559f8f9" +
        "204ce1a7374798374790d56ab57a348b67f309240c1c382c00c0bd666300480048102850180000000000000000008094" +
        "5603000000184b5da77decd9c94648ca02a0240480328934240d09047201120e260050202669486935000000602c759d" +
        "f6a967075f617365534f51698081b0b0ac25c044d7110703208148e4567bab063a856de1ade7eb43fffefd5b1229f4b4" +
        "1696ddc7fc633e0f0014293438caa4314f32b3e9ddbf7ff61cacd1537b91fdf78f2fd5bffffca1996c536e5f08000100" +
        "54004b188b15c24982e4054200d8fffeb7d91f02000000",
    )

  /**
   * An 8 by 4 picture, orange left and green right, carrying a Display P3 ICC profile. Neither half sits on a channel
   * limit, so a conversion to sRGB moves every code.
   */
  public val ICC_DISPLAY_P3_MID: JxlPicture =
    JxlPicture(
      "An 8 by 4 Display P3 picture",
      8,
      4,
      8,
      "ff0a187010c20d8384036472c3bd8a79ec99155afe595842a0d7dd6599f7823e96b559e6bd204c99b73fd7a23f5790d16834" +
        "fa743e7e3b4b2061e0c0610100de353b0e0009000902050a0300000000000000000090321500e018c6cde493cf2192660e1c" +
        "3661f205817642ca540000008063183793a53e67c81b3879e4a43983865e902070e0b0291724899b71ddb2052b17ae5c49ed" +
        "ad3ad0e9323ae897edfdf5df7fffdd11a53f1adbcba839162de6c78c229b73e38a1993ca7b629a8c3f8532cae60c23f0aab7" +
        "fffe3b5fc3bb13da2fa4fffebbafa8fffedbef88bb5c0a8c0b0800010068004b188b15c209aa17c7ad17080120e6f6760e63" +
        "bd777000000000",
    )
}
