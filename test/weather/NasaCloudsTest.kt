package com.phuchienngo.marblemarvelous.weather

import com.phuchienngo.marblemarvelous.space.AuroraActivityProvider
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.DataInputStream
import java.io.FileInputStream
import java.time.LocalDate
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.util.Base64
import java.util.zip.GZIPOutputStream

class NasaCloudsTest {
  @Test
  fun choosesLatestCompleteUtcDate() {
    assertEquals(
      LocalDate.of(2026, 7, 11),
      NasaClouds.latestCompleteDate(LocalDate.of(2026, 7, 12))
    )
  }

  @Test
  fun reusesOnlyCompleteCloudCacheFromSameObservationDate() {
    val cacheDirectory: File = createCacheDirectory()
    val date: LocalDate = LocalDate.of(2026, 7, 11)
    val cache: File = NasaClouds.cacheFile(cacheDirectory)
    val faces: ByteBuffer = ByteBuffer.allocate(NasaClouds.CACHE_FACE_BYTES)
    RandomAccessFile(cache, "rw").use sample@{ file: RandomAccessFile ->
      file.writeBytes(date.toString())
      file.writeByte(123)
      assertFalse(NasaClouds.isCacheCurrent(cacheDirectory, date))
      assertNull(NasaClouds.readCache(cache, faces, expectedDate = date))
      file.setLength(10L + NasaClouds.CACHE_FACE_BYTES)
      return@sample
    }
    assertTrue(NasaClouds.isCacheCurrent(cacheDirectory, date))
    assertFalse(NasaClouds.isCacheCurrent(cacheDirectory, date.minusDays(1)))
    File(cacheDirectory, cache.name + ".tmp").writeText(date.plusDays(1).toString())
    assertNull(NasaClouds.readCache(cache, faces, expectedDate = date.plusDays(1)))
    assertEquals(0, faces.position())
    assertEquals(date, NasaClouds.readCache(cache, faces, expectedDate = null))
    assertEquals(123, faces.get(0).toInt())
    assertFalse(NasaClouds.isCacheCurrent(cacheDirectory, date.plusDays(1)))
  }

  @Test
  fun readsCompressedCacheAndRejectsAnInvalidTrailer() {
    val directory: File = createCacheDirectory()
    val date: LocalDate = LocalDate.of(2026, 7, 11)
    val cache: File = NasaClouds.cacheFile(directory)
    val faces: ByteArray = ByteArray(NasaClouds.CACHE_FACE_BYTES)
    faces[0] = 123
    faces[faces.lastIndex] = 45
    GZIPOutputStream(FileOutputStream(cache)).use writeCache@{ output: GZIPOutputStream ->
      output.write(date.toString().toByteArray(Charsets.US_ASCII))
      output.write(faces)
      return@writeCache
    }
    val buffer: ByteBuffer = ByteBuffer.allocate(faces.size)
    assertTrue(NasaClouds.isCacheCurrent(directory, date))
    assertEquals(date, NasaClouds.readCache(cache, buffer, date))
    assertTrue(faces.contentEquals(buffer.array()))

    RandomAccessFile(cache, "rw").use corruptTrailer@{ file: RandomAccessFile ->
      file.setLength(file.length() - 1)
      return@corruptTrailer
    }
    buffer.clear()
    assertFalse(NasaClouds.isCacheCurrent(directory, date))
    assertNull(NasaClouds.readCache(cache, buffer, date))
    assertEquals(0, buffer.position())
  }

  @Test
  fun rereadsTheSameCacheSnapshotAfterThePathIsReplaced() {
    val date: LocalDate = LocalDate.of(2026, 7, 11)
    val directory: File = createCacheDirectory()
    val file: File = File(directory, "cache.r8")
    val replacement: File = File(directory, "cache.tmp")
    val original: ByteArray = byteArrayOf(1, 2, 3, 4, 5, 6)
    file.writeBytes(date.toString().toByteArray(Charsets.US_ASCII) + original)
    replacement.writeBytes(date.plusDays(1).toString().toByteArray(Charsets.US_ASCII) + ByteArray(NasaClouds.FACE_COUNT))
    FileInputStream(file).use snapshot@{ input: FileInputStream ->
      val buffer: ByteBuffer = ByteBuffer.allocate(NasaClouds.FACE_COUNT)
      repeat(2) readPass@{ pass: Int ->
        buffer.clear()
        val decodedDate: LocalDate? = NasaClouds.readCacheFaces(input, 1, date, null) readFace@{
            _: Int, reader: NasaClouds.CacheFaceReader ->
          reader.readFace(buffer)
          return@readFace
        }
        assertEquals(date, decodedDate)
        assertArrayEquals(original, buffer.array())
        if (pass == 0) {
          Files.move(replacement.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        }
        return@readPass
      }
      return@snapshot
    }
  }

  @Test
  fun restoresPackedPropertyFacesAndRejectsATruncatedStream() {
    val directory: File = createCacheDirectory()
    val date: LocalDate = LocalDate.of(2026, 7, 11)
    val cache: File = NasaCloudProperties.cacheFile(directory)
    val expected: ByteArray = ByteArray(NasaCloudProperties.FACE_BYTES)
    for (offset: Int in expected.indices step NasaCloudProperties.CHANNELS) {
      val pixel: Int = offset / NasaCloudProperties.CHANNELS
      NasaCloudProperties.writeMeasurement(expected, offset, pixel.toByte())
      NasaCloudProperties.writeMeasurement(expected, offset + 2, (pixel / NasaCloudProperties.FACE_SIZE).toByte())
    }
    DataInputStream(ByteArrayInputStream(expected)).use expectedFaces@{ input: DataInputStream ->
      FileOutputStream(cache).use writeCache@{ file: FileOutputStream ->
        file.write(NasaCloudProperties.PACKED_HEADER)
        GZIPOutputStream(file).use packed@{ output: GZIPOutputStream ->
          output.write(date.toString().toByteArray(Charsets.US_ASCII))
          repeat(NasaClouds.FACE_COUNT) packFace@{
            NasaCloudProperties.packLegacyFace(input, output)
            return@packFace
          }
          return@packed
        }
        return@writeCache
      }
      assertEquals(-1, input.read())
      return@expectedFaces
    }

    val buffer: ByteBuffer = ByteBuffer.allocate(expected.size)
    assertEquals(date, NasaClouds.readCache(cache, buffer, expectedDate = date))
    assertTrue(expected.contentEquals(buffer.array()))
    buffer.clear()
    assertNull(NasaClouds.readCache(cache, buffer, expectedDate = date.plusDays(1)))
    assertEquals(0, buffer.position())

    RandomAccessFile(cache, "rw").use truncate@{ file: RandomAccessFile ->
      file.setLength(file.length() - 1)
      return@truncate
    }
    assertNull(NasaClouds.readCache(cache, buffer, expectedDate = date))
    assertEquals(0, buffer.position())
  }

  @Test
  fun reconstructsPairedAndSingleCloudPropertyPlanes() {
    val date: LocalDate = LocalDate.of(2026, 7, 11)
    val file: File = NasaCloudProperties.cacheFile(createCacheDirectory())
    val sampleCount: Int = NasaCloudProperties.PACKED_BYTES / 2
    val heights: ByteArray = ByteArray(sampleCount) height@{ index: Int ->
      return@height ((index / 31) % 256).toByte()
    }
    val thicknesses: ByteArray = ByteArray(sampleCount) thickness@{ index: Int ->
      return@thickness ((index / 71) % 256).toByte()
    }
    for ((height, thickness) in listOf(heights to thicknesses, heights to null, null to thicknesses)) {
      writeSplitProperties(file, date, height, thickness)
      val expected: ByteArray = ByteArray(NasaCloudProperties.FACE_BYTES)
      for (sample in 0 until sampleCount) {
        val offset: Int = sample * NasaCloudProperties.CHANNELS
        NasaCloudProperties.writeMeasurement(expected, offset, height?.get(sample) ?: 0)
        NasaCloudProperties.writeMeasurement(expected, offset + 2, thickness?.get(sample) ?: 0)
      }
      val restored: ByteBuffer = ByteBuffer.allocate(expected.size)
      val bandBytes: Int = 2 * NasaCloudProperties.DECODED_GROUP_BYTES
      val faceBytes: Int = NasaCloudProperties.FACE_BYTES / NasaClouds.FACE_COUNT
      val actualDate: LocalDate? = NasaClouds.readCacheFaces(file, faceBytes, date) readFace@{
          _: Int, reader: NasaClouds.CacheFaceReader ->
        repeat(faceBytes / bandBytes) readBand@{
          restored.limit(restored.position() + bandBytes)
          reader.readBlocks(restored)
          return@readBand
        }
        return@readFace
      }
      assertEquals(date, actualDate)
      assertEquals(expected.size, restored.position())
      assertArrayEquals(expected, restored.array())
    }
  }

  @Test
  fun readsOnlyTheAvailableCloudPropertyPair() {
    val date: LocalDate = LocalDate.of(2026, 7, 11)
    val file: File = NasaCloudProperties.cacheFile(createCacheDirectory())
    val sampleCount: Int = NasaCloudProperties.PACKED_BYTES / 2
    val samples: ByteArray = ByteArray(sampleCount) sample@{ index: Int ->
      return@sample ((index / 13) % 256).toByte()
    }
    val expected: ByteArray = ByteArray(sampleCount * 2)
    for (index in samples.indices) {
      NasaCloudProperties.writeMeasurement(expected, index * 2, samples[index])
    }
    val restored: ByteBuffer = ByteBuffer.allocate(expected.size)
    val faceBytes: Int = expected.size / NasaClouds.FACE_COUNT
    for (product in NasaCloudProperties.Product.entries) {
      if (product == NasaCloudProperties.Product.HEIGHT) {
        writeSplitProperties(file, date, samples, null)
      } else {
        writeSplitProperties(file, date, null, samples)
      }
      FileInputStream(file).use snapshot@{ cache: FileInputStream ->
        assertEquals(product, NasaCloudPropertyCache.readSingleProduct(cache))
        restored.clear()
        val actualDate: LocalDate? = NasaClouds.readCacheFaces(cache, faceBytes, date, product) face@{
            _: Int, reader: NasaClouds.CacheFaceReader ->
          reader.readFace(restored)
          return@face
        }
        assertEquals(date, actualDate)
        assertEquals(expected.size, restored.position())
        assertArrayEquals(expected, restored.array())
        return@snapshot
      }
    }
  }

  @Test
  fun rejectsCloudPropertyPlanesWithADamagedGzipTrailer() {
    val date: LocalDate = LocalDate.of(2026, 7, 11)
    val file: File = NasaCloudProperties.cacheFile(createCacheDirectory())
    writeSplitProperties(file, date, null, ByteArray(NasaCloudProperties.PACKED_BYTES / 2))
    RandomAccessFile(file, "rw").use corruptCrc@{ output: RandomAccessFile ->
      output.seek(output.length() - 8)
      output.writeInt(0)
      return@corruptCrc
    }
    val restored: ByteBuffer = ByteBuffer.allocate(NasaCloudProperties.FACE_BYTES)
    assertNull(NasaClouds.readCache(file, restored, date))
    assertEquals(0, restored.position())
  }

  private fun writeSplitProperties(file: File, date: LocalDate, height: ByteArray?, thickness: ByteArray?) {
    NasaCloudPropertyCache.start(file, date)
    val heightBytes: Int = appendPlane(file, height)
    val thicknessBytes: Int = appendPlane(file, thickness)
    NasaCloudPropertyCache.finish(file, heightBytes, thicknessBytes)
  }

  private fun appendPlane(file: File, samples: ByteArray?): Int {
    if (samples == null) {
      return 0
    }
    val before: Long = file.length()
    GZIPOutputStream(Files.newOutputStream(file.toPath(), StandardOpenOption.APPEND)).use writePlane@{ output: GZIPOutputStream ->
      output.write(samples)
      return@writePlane
    }
    return Math.toIntExact(file.length() - before)
  }

  @Test
  fun distinguishesMissingCloudPropertiesFromMeasuredZero() {
    val palette: NasaCloudProperties.Palette = NasaCloudProperties.Palette(
      byteArrayOf(0xFF.toByte(), 0x67, 0, 0, 0, 0x77, 1, 0xFE.toByte())
    )
    assertEquals(0, palette.decode(0x00FF0000))
    assertEquals(0, palette.decode(0xFF000000.toInt()))
    assertEquals(1, palette.decode(0xFFFF0000.toInt()))
    assertEquals(255, palette.decode(0xFF660077.toInt()))

    val row: ByteArray = ByteArray(6)
    NasaCloudProperties.writeMeasurement(row, 0, 0)
    NasaCloudProperties.writeMeasurement(row, 2, 1)
    NasaCloudProperties.writeMeasurement(row, 4, 255.toByte())
    val decoded: List<Int> = row.map { value: Byte ->
      return@map value.toInt() and 255
    }
    assertEquals(listOf(0, 0, 0, 255, 255, 255), decoded)
  }

  @Test
  fun supplementalProductsRequestTheirOwnResolution() {
    val query: String = NasaClouds
      .cloudImageUri(
        date = LocalDate.of(2026, 7, 11),
        layer = NasaCloudProperties.Product.OPTICAL_THICKNESS.layer,
        width = NasaCloudProperties.WIDTH,
        height = NasaCloudProperties.HEIGHT
      )
      .query
    assertTrue(query.contains("LAYERS=MODIS_Aqua_Cloud_Optical_Thickness&"))
    assertTrue(query.contains("&WIDTH=2048&HEIGHT=1024&"))
  }

  @Test
  fun buildsKeylessNasaGibsCloudFractionUri() {
    val uri: java.net.URI =
      NasaClouds.cloudImageUri(
        date = LocalDate.of(2026, 7, 11),
        layer = "MODIS_Aqua_Cloud_Fraction_Day"
      )

    assertEquals("https", uri.scheme)
    assertEquals("gibs.earthdata.nasa.gov", uri.host)
    assertEquals("/wms/epsg4326/best/wms.cgi", uri.path)
    assertEquals(
      "SERVICE=WMS&REQUEST=GetMap&VERSION=1.1.1" +
        "&LAYERS=MODIS_Aqua_Cloud_Fraction_Day&STYLES=default" +
        "&FORMAT=image/png&TRANSPARENT=true&SRS=EPSG:4326" +
        "&BBOX=-180,-90,180,90&WIDTH=4096&HEIGHT=2048&TIME=2026-07-11",
      uri.rawQuery
    )
  }

  @Test
  fun decodesNasaCloudFractionColormapAndRejectsNoData() {
    assertEquals(0, NasaClouds.decodeCloudPercentage(LOW_CLOUD_COLOR))
    assertEquals(50, NasaClouds.decodeCloudPercentage(MEDIUM_CLOUD_COLOR))
    assertEquals(100, NasaClouds.decodeCloudPercentage(FULL_CLOUD_COLOR))
    assertNull(NasaClouds.decodeCloudPercentage(TRANSPARENT_NO_DATA))
    assertNull(NasaClouds.decodeCloudPercentage(UNKNOWN_OPAQUE_COLOR))
  }

  @Test
  fun mergeKeepsFirstObservationAndOnlyFillsMissingPixels() {
    val observations: NasaClouds.CloudObservationMerge = mergeWithCommittedObservation()
    val encodedClouds: NasaCloudCoverage = observations.coverage
    val nasaPixels: IntArray =
      intArrayOf(FULL_CLOUD_COLOR, MEDIUM_CLOUD_COLOR, TRANSPARENT_NO_DATA)

    assertTrue(observations.readImage nextImage@{ _: () -> Unit ->
      observations.mergeRow(nasaPixels, rowOffset = 0)
      assertEquals(NO_DATA_ENCODED, encodedClouds[0])
      return@nextImage true
    })

    assertEquals(1, observations.commit())
    assertEquals(FULL_CLOUD_ENCODED, encodedClouds[0])
    assertEquals(EXISTING_CLOUD_ENCODED, encodedClouds[1])
    assertEquals(NO_DATA_ENCODED, encodedClouds[2])
  }

  @Test
  fun discardsAnIncompleteObservationBeforeTryingTheNextImage() {
    val cloud: NasaCloudCoverage = coverageOf(0, 0, 0)
    val observations: NasaClouds.CloudObservationMerge = NasaClouds.CloudObservationMerge(cloud, File(createCacheDirectory(), "pending"))
    assertFalse(observations.readImage incomplete@{ _: () -> Unit ->
      observations.mergeRow(intArrayOf(FULL_CLOUD_COLOR), rowOffset = 0)
      return@incomplete false
    })
    assertEquals(NO_DATA_ENCODED, cloud[0])
    assertEquals(0, observations.commit())
  }

  @Test
  fun retriesAnImageWithoutErasingCommittedObservations() {
    val observations: NasaClouds.CloudObservationMerge = mergeWithCommittedObservation()
    val cloud: NasaCloudCoverage = observations.coverage
    assertTrue(observations.readImage fallback@{ rewind: () -> Unit ->
      observations.mergeRow(intArrayOf(FULL_CLOUD_COLOR), rowOffset = 0)
      rewind()
      observations.mergeRow(intArrayOf(FULL_CLOUD_COLOR), rowOffset = 2)
      return@fallback true
    })
    assertEquals(1, observations.commit())
    assertEquals(NO_DATA_ENCODED, cloud[0])
    assertEquals(EXISTING_CLOUD_ENCODED, cloud[1])
    assertEquals(FULL_CLOUD_ENCODED, cloud[2])
  }

  private fun mergeWithCommittedObservation(): NasaClouds.CloudObservationMerge {
    val observations: NasaClouds.CloudObservationMerge =
      NasaClouds.CloudObservationMerge(coverageOf(0, 0, 0), File(createCacheDirectory(), "pending"))
    assertTrue(observations.readImage firstImage@{ _: () -> Unit ->
      observations.mergeRow(intArrayOf(0xFF0000FF.toInt()), rowOffset = 1)
      return@firstImage true
    })
    assertEquals(1, observations.commit())
    return observations
  }

  @Test
  fun streamsOpaqueSamplesAndNormalizesTransparentPixels() {
    val file: File = File(createCacheDirectory(), "rgba.png")
    file.writeBytes(Base64.getDecoder().decode(
      "iVBORw0KGgoAAAANSUhEUgAAAAIAAAACCAYAAABytg0kAAAAGklEQVR4nGP4z8D6n52Dk4EhjaH8P8Mdhv8ALuQF0yRT5N8AAAAASUVORK5CYII="
    ))
    val pixels: MutableList<Int> = mutableListOf()
    assertTrue(NasaCloudImageRows.readRgbaPng(file, 2, 2) scanline@{ _: Int, row: IntArray ->
      pixels.addAll(row.toList())
      return@scanline
    })
    assertEquals(listOf(FULL_CLOUD_COLOR, 0, LOW_CLOUD_COLOR, 0xFF00DC00.toInt()), pixels)
  }

  @Test
  fun fillsRemainingSwathGapsFromNearestObservedPixels() {
    val encodedClouds: NasaCloudCoverage = coverageOf(0, LOW_CLOUD_ENCODED, 0, 0, 0, FULL_CLOUD_ENCODED)

    assertTrue(NasaClouds.fillMissingPixels(encodedClouds, width = 3, height = 2))
    assertEquals(
      listOf(
        LOW_CLOUD_ENCODED,
        LOW_CLOUD_ENCODED,
        LOW_CLOUD_ENCODED,
        FULL_CLOUD_ENCODED,
        FULL_CLOUD_ENCODED,
        FULL_CLOUD_ENCODED
      ),
      List(encodedClouds.size) observation@{ index: Int ->
        return@observation encodedClouds[index]
      }
    )
  }

  @Test
  fun fillsMissingRowsFromThePreviousObservationAndLeadingRowsFromTheFirst() {
    val coverage: NasaCloudCoverage = coverageOf(0, 0, 1, 51, 0, 0, 101, 26, 0, 0)
    assertTrue(NasaClouds.fillMissingPixels(coverage, width = 2, height = 5))
    val filled: List<Byte> = List(coverage.size) observation@{ index: Int ->
      return@observation coverage[index]
    }
    assertEquals(listOf<Byte>(1, 51, 1, 51, 1, 51, 101, 26, 101, 26), filled)
  }

  @Test
  fun samplesEquirectangularCloudSourceAtPixelCenters() {
    val source: NasaClouds.EquirectangularCloudSource =
      NasaClouds.EquirectangularCloudSource(
        width = 4,
        height = 2,
        encodedClouds = coverageOf(11, 21, 31, 41, 51, 61, 71, 81)
      )

    assertEquals(26, source.sample(latDeg = 45.0, lonDeg = -135.0))
    assertEquals(204, source.sample(latDeg = -45.0, lonDeg = 135.0))
  }

  @Test
  fun compactObservationsPreserveEveryCoverageByte() {
    val observations: ByteArray = ByteArray(101) encodeObservation@{ percentage: Int ->
      return@encodeObservation (percentage + 1).toByte()
    }
    val source: NasaClouds.EquirectangularCloudSource =
      NasaClouds.EquirectangularCloudSource(width = observations.size, height = 1, encodedClouds = coverageOf(*observations))

    for (percentage: Int in observations.indices) {
      val longitude: Double = -180.0 + (percentage + 0.5) * 360.0 / observations.size
      assertEquals((percentage * 255 + 50) / 100, source.sample(latDeg = 0.0, lonDeg = longitude))
    }
  }

  private fun coverageOf(vararg observations: Byte): NasaCloudCoverage {
    val coverage: NasaCloudCoverage =
      NasaCloudCoverage(observations.size, ByteBuffer.allocate(NasaCloudCoverage.storageBytes(observations.size)))
    for (index: Int in observations.indices) {
      coverage[index] = observations[index]
    }
    return coverage
  }

  @Test
  fun retriesOnlyTransientHttpStatuses() {
    assertTrue(NasaClouds.isRetriableStatusCode(408))
    assertTrue(NasaClouds.isRetriableStatusCode(429))
    assertTrue(NasaClouds.isRetriableStatusCode(500))
    assertFalse(NasaClouds.isRetriableStatusCode(401))
    assertFalse(NasaClouds.isRetriableStatusCode(403))
    assertFalse(NasaClouds.isRetriableStatusCode(404))
  }

  @Test
  fun smoothCloudRowsFeathersEdgesWithoutFillingEmptySpace() {
    val emptyRow: ByteArray = byteArrayOf(0, 0, 0, 0, 0)
    val currentRow: ByteArray = byteArrayOf(0, 0, STRONG_CLOUD.toByte(), 0, 0)
    val outputRow: ByteArray = ByteArray(currentRow.size)

    NasaClouds.smoothCloudRows(
      previousRow = emptyRow,
      currentRow = currentRow,
      nextRow = emptyRow,
      outputRow = outputRow
    )

    val emptyLeft: Int = outputRow[0].toInt() and 0xFF
    val featheredEdge: Int = outputRow[1].toInt() and 0xFF
    val softCore: Int = outputRow[2].toInt() and 0xFF

    assertEquals(NO_CLOUD, emptyLeft)
    assertTrue(featheredEdge > SOFT_EDGE_MINIMUM)
    assertTrue(softCore > SOFT_CORE_MINIMUM)
    assertTrue(softCore > featheredEdge)
    assertTrue(softCore > featheredEdge * MINIMUM_CORE_TO_EDGE_RATIO)
  }

  @Test
  fun parsesObjectBasedAuroraFeedWithPlatformJson() {
    val json: String = """[{"time_tag":"header"},{"Kp":4.5}]"""

    assertEquals(0.575f, requireNotNull(AuroraActivityProvider.parseActivity(json)), 0.0001f)
  }

  @Test
  fun parsesLegacyAuroraFeedWithPlatformJson() {
    val json: String = """[["time_tag","Kp"],["2026-07-12", "9"]]"""

    assertEquals(1.0f, requireNotNull(AuroraActivityProvider.parseActivity(json)), 0.0001f)
  }

  private fun createCacheDirectory(): File {
    val directory: File =
      File(
        System.getProperty("java.io.tmpdir"),
        "nasa-cloud-cache-test-${System.nanoTime()}"
      )
    directory.mkdirs()
    return directory
  }

  companion object {
    private const val LOW_CLOUD_COLOR: Int = 0xFF660077.toInt()
    private const val MEDIUM_CLOUD_COLOR: Int = 0xFF00DC00.toInt()
    private const val FULL_CLOUD_COLOR: Int = 0xFFFF0005.toInt()
    private const val TRANSPARENT_NO_DATA: Int = 0x00C0C0C0
    private const val UNKNOWN_OPAQUE_COLOR: Int = 0xFF123456.toInt()

    private const val NO_DATA_ENCODED: Byte = 0
    private const val LOW_CLOUD_ENCODED: Byte = 1
    private const val EXISTING_CLOUD_ENCODED: Byte = 26
    private const val FULL_CLOUD_ENCODED: Byte = 101

    private const val NO_CLOUD: Int = 0
    private const val STRONG_CLOUD: Int = 180
    private const val SOFT_EDGE_MINIMUM: Int = 40
    private const val SOFT_CORE_MINIMUM: Int = 100
    private const val MINIMUM_CORE_TO_EDGE_RATIO: Int = 3
  }
}
