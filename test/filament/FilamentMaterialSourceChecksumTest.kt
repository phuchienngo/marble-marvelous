package com.phuchienngo.marblemarvelous.filament

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.security.MessageDigest

/**
 * Guards against the precompiled `.filamat` packages under assets drifting from
 * their `.mat` sources under materials. `matc` is run manually, so this test —
 * which needs no matc — fails when a `.mat` is edited without regenerating its
 * `.filamat` and updating the recorded checksum.
 */
class FilamentMaterialSourceChecksumTest {
  @Test
  fun cloudAndShadowDistinguishWeatherCoverageFromBundledDensity() {
    for (name: String in listOf("earth.mat", "cloud-shell.mat")) {
      val source: String = File(materialsDirectory(), name).readText()
      assertTrue(name, source.contains("type : bool, name : ${FilamentEarthMaterial.HAS_WEATHER}"))
      assertTrue(name, source.contains("if (materialParams.${FilamentEarthMaterial.HAS_WEATHER})"))
    }
  }

  @Test
  fun weatherAndShadowUseTheSameGeographicAxesAsTheEarth() {
    for (name: String in listOf("earth.mat", "cloud-shell.mat")) {
      val source: String = File(materialsDirectory(), name).readText()
      assertTrue(name, source.contains("float3 cloudLookup = lookup;"))
      assertTrue(name, source.contains("float3 cloudLightVector = lightVector;"))
    }
  }

  @Test
  fun materialSourcesMatchRecordedChecksums() {
    val materialsDir: File = materialsDirectory()
    val checksumFile: File = File(materialsDir, CHECKSUM_FILE)
    assertTrue("Missing $CHECKSUM_FILE", checksumFile.isFile)

    val recorded: MutableMap<String, String> = mutableMapOf()
    for (line: String in checksumFile.readLines()) {
      if (!line.isBlank()) {
        val separator: Int = line.indexOf('=')
        recorded[line.substring(0, separator)] = line.substring(separator + 1)
      }
    }
    val matFiles: Array<out File> = materialsDir
      .listFiles { file: File ->
        return@listFiles file.extension == "mat"
      }
      .orEmpty()
    assertTrue("No .mat sources found in $materialsDir", matFiles.isNotEmpty())

    for (matFile: File in matFiles) {
      val expected: String? = recorded[matFile.name]
      assertNotNull(
        "No recorded checksum for ${matFile.name}; run matc and update $CHECKSUM_FILE",
        expected
      )
      assertEquals(
        "${matFile.name} changed but ${matFile.nameWithoutExtension}.filamat was not recompiled. " +
            "Run matc (e.g. `matc -o assets/filament/earth.filamat " +
            "materials/earth.mat`) and commit the updated .filamat plus $CHECKSUM_FILE.",
        expected,
        sha256(matFile)
      )
    }
  }

  private fun sha256(file: File): String =
    MessageDigest
      .getInstance("SHA-256")
      .digest(file.readBytes())
      .joinToString("") { byte: Byte ->
        return@joinToString "%02x".format(byte)
      }

  private fun materialsDirectory(): File {
    val dir: File = File("materials")
    check(dir.isDirectory) {
      return@check "Unable to find materials directory from ${File(".").absolutePath}"
    }
    return dir
  }

  private companion object {
    const val CHECKSUM_FILE: String = "checksums.sha256"
  }
}
