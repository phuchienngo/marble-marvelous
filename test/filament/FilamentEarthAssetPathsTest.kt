package com.phuchienngo.marblemarvelous.filament

import com.google.android.filament.Texture
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.tukaani.xz.XZInputStream
import java.io.File
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

class FilamentEarthAssetPathsTest {
  @Test
  fun usesImportedCloudDetailIndependentlyOfTheSurfaceTextures() {
    assertEquals("astronomy/clouds.ktx.xz", FilamentEarthTextures.cloudDetailAsset(setOf("clouds.ktx.xz")))
    assertEquals("earth/clouds.ktx.xz", FilamentEarthTextures.cloudDetailAsset(setOf("day.ktx.xz", "night.ktx.xz")))
  }

  @Test
  fun astronomyRequiresAllThreeTextures() {
    val complete: Set<String> = setOf("day.ktx.xz", "night.ktx.xz", "clouds.ktx.xz")
    assertTrue(FilamentEarthTextures.hasAstronomySet(complete))
    for (missing: String in complete) {
      assertFalse(FilamentEarthTextures.hasAstronomySet(complete - missing))
    }
  }

  @Test
  fun validatesImportedCubemapLevelsWhenPresent() {
    val directory: File = File("assets/astronomy")
    if (!directory.isDirectory) {
      return
    }
    for ((name, size) in mapOf("day" to 2048, "night" to 1984, "clouds" to 1024)) {
      val bytes: ByteArray = File(directory, "$name.ktx.xz").inputStream().use packedTexture@{ input: InputStream ->
        return@packedTexture XZInputStream(input).use textureData@{ unpacked: XZInputStream ->
          return@textureData unpacked.readBytes()
        }
      }
      val data: ByteBuffer = ByteBuffer
        .wrap(bytes)
        .order(ByteOrder.LITTLE_ENDIAN)
      assertEquals(0x9274, data.getInt(28))
      assertEquals(size, data.getInt(36))
      assertEquals(size, data.getInt(40))
      assertEquals(6, data.getInt(52))
      assertEquals(FilamentEarthTextures.mipLevelCount(size), data.getInt(56))
      var offset = 64 + data.getInt(60)
      for (level in 0 until data.getInt(56)) {
        val blocks: Int = ((size shr level) + 3) / 4
        val faceBytes: Int = blocks * blocks * 8
        assertEquals(faceBytes, data.getInt(offset))
        offset += 4 + faceBytes * 6
      }
      assertEquals(data.limit(), offset)
    }
  }

  @Test
  fun usesEveryBundledSeasonalDayMapAsset() {
    val bundledDayMaps: MutableSet<String> = mutableSetOf()
    for (file: File in earthAssetDirectory().listFiles().orEmpty()) {
      if (file.name.startsWith(DAY_MAP_PREFIX) && file.name.endsWith(KTX_EXTENSION)) {
        bundledDayMaps.add("earth/${file.name}")
      }
    }
    val usedDayMaps: MutableSet<String> = mutableSetOf()
    for (month: Int in 1..12) {
      usedDayMaps.add(FilamentEarthAssetPaths.dayMapForMonth(month))
    }

    assertEquals(
      "Every bundled dayMap-*.ktx.xz asset should be reachable from dayMapForMonth.",
      bundledDayMaps,
      usedDayMaps
    )
  }

  @Test
  fun picksWinterDayMapForDecemberJanuaryAndFebruary() {
    assertEquals("earth/dayMap-Winter.ktx.xz", FilamentEarthAssetPaths.dayMapForMonth(12))
    assertEquals("earth/dayMap-Winter.ktx.xz", FilamentEarthAssetPaths.dayMapForMonth(1))
    assertEquals("earth/dayMap-Winter.ktx.xz", FilamentEarthAssetPaths.dayMapForMonth(2))
  }

  @Test
  fun picksSummerDayMapForJuneJulyAndAugust() {
    assertEquals("earth/dayMap-Summer.ktx.xz", FilamentEarthAssetPaths.dayMapForMonth(6))
    assertEquals("earth/dayMap-Summer.ktx.xz", FilamentEarthAssetPaths.dayMapForMonth(7))
    assertEquals("earth/dayMap-Summer.ktx.xz", FilamentEarthAssetPaths.dayMapForMonth(8))
  }

  @Test
  fun picksSpringFallDayMapForRemainingMonths() {
    assertEquals("earth/dayMap-Spring-Fall.ktx.xz", FilamentEarthAssetPaths.dayMapForMonth(3))
    assertEquals("earth/dayMap-Spring-Fall.ktx.xz", FilamentEarthAssetPaths.dayMapForMonth(5))
    assertEquals("earth/dayMap-Spring-Fall.ktx.xz", FilamentEarthAssetPaths.dayMapForMonth(9))
    assertEquals("earth/dayMap-Spring-Fall.ktx.xz", FilamentEarthAssetPaths.dayMapForMonth(11))
  }

  @Test
  fun cloudMaskUsesCompleteMipmapChain() {
    assertEquals(11, FilamentEarthTextures.mipLevelCount(faceSize = 1024))
  }

  @Test
  fun downsamplesCloudPropertiesWithinEachFaceAndChannel() {
    val base: ByteBuffer = ByteBuffer.allocate(6 * 2 * 2 * 4)
    for (face: Int in 0 until 6) {
      for (pixel: Int in 0 until 4) {
        for (channel: Int in 0 until 4) {
          base.put((face * 32 + pixel * 4 + channel).toByte())
        }
      }
    }
    base.flip()
    val mip: ByteBuffer = FilamentEarthTextures.downsampleCloudFaces(base, sourceFaceSize = 2, channels = 4)
    assertEquals(24, mip.remaining())
    for (face: Int in 0 until 6) {
      for (channel: Int in 0 until 4) {
        assertEquals(face * 32 + channel + 6, mip.get().toInt() and 0xFF)
      }
    }
  }

  @Test
  fun earthTexturesUseCubemapSamplingAcrossFaceEdges() {
    assertEquals(
      Texture.Sampler.SAMPLER_CUBEMAP,
      FilamentKtxCubeTextureArrayLoader.TEXTURE_TARGET
    )
    assertEquals(
      Texture.Sampler.SAMPLER_CUBEMAP,
      FilamentEarthTextures.CLOUD_MASK_TEXTURE_TARGET
    )
  }

  @Test
  fun compressedCubemapUploadCoversAllFacesInOneRegion() {
    val layout: FilamentKtxCubeTextureArrayLoader.CubemapUploadLayout =
      FilamentKtxCubeTextureArrayLoader.cubemapUploadLayout(faceBytes = 16)

    assertEquals(96, layout.descriptorBytes)
    assertEquals(layout.levelBytes, layout.descriptorBytes)
  }

  @Test(expected = IllegalArgumentException::class)
  fun rejectsInvalidMonth() {
    FilamentEarthAssetPaths.dayMapForMonth(13)
  }

  private fun earthAssetDirectory(): File {
    val dir: File = File("assets/earth")
    check(dir.isDirectory) {
      return@check "Unable to find assets/earth from ${File(".").absolutePath}"
    }
    return dir
  }

  private companion object {
    const val DAY_MAP_PREFIX: String = "dayMap-"
    const val KTX_EXTENSION: String = ".ktx.xz"
  }
}
