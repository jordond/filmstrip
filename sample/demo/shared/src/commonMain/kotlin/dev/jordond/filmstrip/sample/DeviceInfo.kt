package dev.jordond.filmstrip.sample

public class DeviceInfo(
  public val platform: String,
  public val model: String,
  public val operatingSystem: String,
  public val details: Map<String, String>,
)

public expect fun deviceInfo(): DeviceInfo
