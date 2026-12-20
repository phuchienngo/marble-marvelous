package com.phuchienngo.marblemarvelous.filament

import com.google.android.filament.Texture
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.tukaani.xz.XZInputStream
import java.io.ByteArrayInputStream
import java.io.DataInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.Channels
import java.nio.channels.ReadableByteChannel
import java.security.DigestInputStream
import java.security.MessageDigest
import java.util.HexFormat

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

    val packedDirectory: File = File("assets/${FilamentSeasonalDayMap.DIRECTORY}")
    if (packedDirectory.exists()) {
      assertTrue(FilamentSeasonalDayMap.isAvailable(packedDirectory.list().orEmpty()))
      assertTrue(bundledDayMaps.isEmpty())
      assertEquals(RAW_SEASONAL_HASHES.keys, usedDayMaps)
      return
    }

    assertEquals(
      "Every bundled dayMap-*.ktx.xz asset should be reachable from dayMapForMonth.",
      bundledDayMaps,
      usedDayMaps
    )
  }

  @Test
  fun packedCubemapsRestoreTheOriginalEtc2Blocks() {
    for ((asset, expected) in CUBEMAP_PAYLOAD_HASHES) {
      val file: File = File("assets/$asset")
      if (asset.startsWith("astronomy/") && !file.isFile) {
        continue
      }
      val digest: MessageDigest = MessageDigest.getInstance("SHA-256")
      DataInputStream(openCubemap(asset)).use texture@{ input: DataInputStream ->
        val header: ByteBuffer = ByteBuffer.wrap(input.readNBytes(64)).order(ByteOrder.LITTLE_ENDIAN)
        val layout: FilamentKtxTiles.Layout = FilamentKtxTiles.readMetadata(input, header.getInt(60))
        val channel: ReadableByteChannel = Channels.newChannel(input)
        val tile: ByteBuffer = FilamentKtxTiles.allocateTile()
        for (level: Int in 0 until header.getInt(56)) {
          val faceBlocks: Int = ((header.getInt(36) shr level) + 3) / 4
          val faceBytes: Int = Integer.reverseBytes(input.readInt())
          assertEquals(FilamentKtxTiles.rowBytes(faceBlocks) * faceBlocks, faceBytes)
          repeat(6) face@{
            digestFace(channel, faceBlocks, layout, tile, digest)
            return@face
          }
        }
        assertEquals(-1, input.read())
        return@texture
      }
      assertEquals(asset, expected, HexFormat.of().formatHex(digest.digest()))
    }
  }

  private fun digestFace(
    channel: ReadableByteChannel,
    faceBlocks: Int,
    layout: FilamentKtxTiles.Layout,
    tile: ByteBuffer,
    digest: MessageDigest
  ) {
    val regionBlocks: Int = FilamentKtxTiles.squareRegionBlocks(faceBlocks, layout)
    val regionRowBytes: Int = FilamentKtxTiles.rowBytes(regionBlocks)
    val targets: List<ByteBuffer> = List(faceBlocks / regionBlocks) createTarget@{ _: Int ->
      return@createTarget ByteBuffer.allocate(regionBlocks * regionRowBytes)
    }
    for (firstRow: Int in 0 until faceBlocks step regionBlocks) {
      for (target: ByteBuffer in targets) {
        target.clear()
      }
      FilamentKtxTiles.readRegionRow(channel, faceBlocks, regionBlocks, regionBlocks, layout, tile) target@{ index: Int ->
        return@target targets[index]
      }
      for (row: Int in 0 until regionBlocks) {
        for (target: ByteBuffer in targets) {
          digest.update(target.slice(row * regionRowBytes, regionRowBytes))
        }
      }
    }
  }

  @Test
  fun reconstructsEachCompleteSeasonalKtx() {
    for ((path, hash) in RAW_SEASONAL_HASHES) {
      val digest: MessageDigest = MessageDigest.getInstance("SHA-256")
      DigestInputStream(openCubemap(path), digest).use unpacked@{ input: DigestInputStream ->
        input.transferTo(OutputStream.nullOutputStream())
        return@unpacked
      }
      assertEquals(path, hash, HexFormat.of().formatHex(digest.digest()))
    }
  }

  @Test(expected = IOException::class)
  fun rejectsExtraDataInASharedTextureStream() {
    val plan: ByteArray = ByteBuffer.allocate(13)
      .putInt(0x53444D31)
      .putInt(8)
      .putInt(8)
      .put(0xE0.toByte())
      .array()
    FilamentSeasonalDayMap.open(1) openPart@{ path: String ->
      val bytes: ByteArray = if (path.endsWith("/plan.xz")) {
        plan
      } else {
        ByteArray(9)
      }
      return@openPart ByteArrayInputStream(bytes)
    }.use unpacked@{ texture: FilamentSeasonalDayMap ->
      texture.readBytes()
      return@unpacked
    }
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
    val mip: ByteBuffer = ByteBuffer.allocate(24)
    FilamentEarthTextures.downsampleCloudFaces(base, mip, sourceFaceSize = 2, channels = 4)
    assertEquals(24, mip.remaining())
    for (face: Int in 0 until 6) {
      for (channel: Int in 0 until 4) {
        assertEquals(face * 32 + channel + 6, mip.get().toInt() and 0xFF)
      }
    }
  }

  @Test
  fun downsamplesConsecutiveBaseUploadBandsInFaceOrder() {
    val base: ByteBuffer = ByteBuffer.allocate(4 * 4 * 4)
    for (index: Int in 0 until base.capacity()) {
      base.put(index.toByte())
    }
    base.flip()
    val mip: ByteBuffer = ByteBuffer.allocate(2 * 2 * 4)
    for (row: Int in 0 until 4 step 2) {
      val band: ByteBuffer = base.slice(row * 4 * 4, 2 * 4 * 4)
      FilamentEarthTextures.downsampleCloudRows(band, mip, sourceWidth = 4, sourceRows = 2, channels = 4, sourceOffset = 0)
    }
    assertArrayEquals(byteArrayOf(10, 11, 12, 13, 18, 19, 20, 21, 42, 43, 44, 45, 50, 51, 52, 53), mip.array())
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

  private fun openCubemap(path: String): InputStream {
    val seasonMask: Int? = FilamentEarthAssetPaths.seasonalPackMask(path)
    val directory: File = File("assets/${FilamentSeasonalDayMap.DIRECTORY}")
    if (seasonMask != null && FilamentSeasonalDayMap.isAvailable(directory.list().orEmpty())) {
      return FilamentSeasonalDayMap.open(seasonMask) openPart@{ asset: String ->
        return@openPart XZInputStream(File("assets/$asset").inputStream().buffered())
      }
    }
    return XZInputStream(File("assets/$path").inputStream().buffered())
  }

  private companion object {
    const val DAY_MAP_PREFIX: String = "dayMap-"
    const val KTX_EXTENSION: String = ".ktx.xz"
    val RAW_SEASONAL_HASHES: Map<String, String> = mapOf(
      "earth/dayMap-Spring-Fall.ktx.xz" to "3ca9077f5e4e41df0f33c9d52b2506a494c5a4e0aba1ae6b9ba46fd2d27a2c1b",
      "earth/dayMap-Summer.ktx.xz" to "68499ae5c8d97ca98231daf656f05d8544305ee468f0b84a40de84d33b96e8fa",
      "earth/dayMap-Winter.ktx.xz" to "7a8f43a2770f02e2c02b0a9c6bfabcfaee56c38696fa02ff0f603c49bf796eef"
    )
    val CUBEMAP_PAYLOAD_HASHES: Map<String, String> = mapOf(
      "astronomy/clouds.ktx.xz" to "c25f90c91e0c89431227797d99b5618aa51f4181bdd6487731efc4b16bad8cdf",
      "astronomy/day.ktx.xz" to "cbb813b633ea0c0b93f486f9ae586b5a3fdb6f6ece4a85205f2cf8f070532b0f",
      "astronomy/night.ktx.xz" to "466e1f4a29fa589cb5cfe1cffc82dce9f65ae72dfb16e826b12e41dc3737a795",
      "earth/dayMap-Spring-Fall.ktx.xz" to "e92284e25226dd127c22b4bca43f193c17910fd37e53db19b7048b2b55060a6d",
      "earth/dayMap-Summer.ktx.xz" to "31972cfc972615e8b9378d5ee7d6e2fe3f5cc1837bd319ae56bab676ed717581",
      "earth/dayMap-Winter.ktx.xz" to "617e39617940b97ed0ec9d80eecf0e23ff8754f0d225f1cee6072a19c3fb6893",
      "earth/nightMap.ktx.xz" to "261e37d5a4044066c213d1aeea2d5a7c3443a342f45ceecf4f3cb3e2bb52c61e"
    )
  }
}
