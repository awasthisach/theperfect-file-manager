package com.theperfectfilemanager

import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test

class SbomArtifactPolicyTest {

  private fun repoRoot(): File {
    val cwd = File(System.getProperty("user.dir") ?: ".")
    return if (File(cwd, "settings.gradle.kts").exists()) cwd else cwd.parentFile
  }

  @Test
  fun ciUploadsTheNestedCycloneDxAggregateSbomJsonAndXml() {
    val workflow = File(repoRoot(), ".github/workflows/ci.yml").readText()

    assertTrue(
      "CI must upload the CycloneDX aggregate JSON generated under app/build/reports/cyclonedx",
      workflow.contains("app/build/reports/cyclonedx/bom.json"),
    )
    assertTrue(
      "CI must upload the CycloneDX aggregate XML generated under app/build/reports/cyclonedx",
      workflow.contains("app/build/reports/cyclonedx/bom.xml"),
    )
  }
}
