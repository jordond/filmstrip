val centralMirror = "https://maven-central.storage-download.googleapis.com/maven2/"

beforeSettings {
  @Suppress("UnstableApiUsage")
  dependencyResolutionManagement.repositories.maven {
    name = "MavenCentralMirror"
    url = uri(centralMirror)
    mavenContent {
      releasesOnly()
      excludeGroupAndSubgroups("androidx")
      excludeGroupAndSubgroups("android")
      excludeGroupAndSubgroups("com.android")
    }
  }
}

