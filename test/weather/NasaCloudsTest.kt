package com.phuchienngo.marblemarvelous.weather

import com.phuchienngo.marblemarvelous.space.AuroraActivityProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.DataInputStream
import java.time.LocalDate
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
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
  fun distinguishesMissingCloudPropertiesFromMeasuredZero() {
    val palette: NasaCloudProperties.Palette = NasaCloudProperties.Palette(listOf("# Color and measurement", "ff0000 1", "660077 255"))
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
    val encodedClouds: ByteArray = byteArrayOf(0, EXISTING_CLOUD_ENCODED, 0)
    val nasaPixels: IntArray =
      intArrayOf(FULL_CLOUD_COLOR, MEDIUM_CLOUD_COLOR, TRANSPARENT_NO_DATA)

    val observations: NasaClouds.CloudObservationMerge = NasaClouds.CloudObservationMerge(ByteBuffer.wrap(encodedClouds))
    observations.mergeRow(nasaPixels, rowOffset = 0)

    assertEquals(1, observations.commit())
    assertEquals(FULL_CLOUD_ENCODED, encodedClouds[0])
    assertEquals(EXISTING_CLOUD_ENCODED, encodedClouds[1])
    assertEquals(NO_DATA_ENCODED, encodedClouds[2])
  }

  @Test
  fun discardsAnIncompleteObservationBeforeTryingTheNextImage() {
    val cloud: ByteArray = byteArrayOf(0, EXISTING_CLOUD_ENCODED, 0)
    val observations: NasaClouds.CloudObservationMerge = NasaClouds.CloudObservationMerge(ByteBuffer.wrap(cloud))
    assertFalse(observations.readImage incomplete@{ _: () -> Unit ->
      observations.mergeRow(intArrayOf(FULL_CLOUD_COLOR), rowOffset = 0)
      return@incomplete false
    })
    assertEquals(listOf(NO_DATA_ENCODED, EXISTING_CLOUD_ENCODED, NO_DATA_ENCODED), cloud.toList())
    assertEquals(0, observations.commit())
  }

  @Test
  fun retriesAnImageWithoutErasingCommittedObservations() {
    val cloud: ByteBuffer = ByteBuffer.allocateDirect(3)
    cloud.put(1, EXISTING_CLOUD_ENCODED)
    val observations: NasaClouds.CloudObservationMerge = NasaClouds.CloudObservationMerge(cloud)
    assertTrue(observations.readImage fallback@{ rewind: () -> Unit ->
      observations.mergeRow(intArrayOf(FULL_CLOUD_COLOR), rowOffset = 0)
      rewind()
      observations.mergeRow(intArrayOf(FULL_CLOUD_COLOR), rowOffset = 2)
      return@fallback true
    })
    assertEquals(1, observations.commit())
    assertEquals(NO_DATA_ENCODED, cloud.get(0))
    assertEquals(EXISTING_CLOUD_ENCODED, cloud.get(1))
    assertEquals(FULL_CLOUD_ENCODED, cloud.get(2))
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
    val encodedClouds: ByteArray =
      byteArrayOf(
        0,
        LOW_CLOUD_ENCODED,
        0,
        0,
        0,
        FULL_CLOUD_ENCODED
      )

    assertTrue(NasaClouds.fillMissingPixels(ByteBuffer.wrap(encodedClouds), width = 3, height = 2))
    assertEquals(
      listOf(
        LOW_CLOUD_ENCODED,
        LOW_CLOUD_ENCODED,
        LOW_CLOUD_ENCODED,
        FULL_CLOUD_ENCODED,
        FULL_CLOUD_ENCODED,
        FULL_CLOUD_ENCODED
      ),
      encodedClouds.toList()
    )
  }

  @Test
  fun samplesEquirectangularCloudSourceAtPixelCenters() {
    val source: NasaClouds.EquirectangularCloudSource =
      NasaClouds.EquirectangularCloudSource(
        width = 4,
        height = 2,
        encodedClouds = ByteBuffer.wrap(byteArrayOf(11, 21, 31, 41, 51, 61, 71, 81))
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
      NasaClouds.EquirectangularCloudSource(width = observations.size, height = 1, encodedClouds = ByteBuffer.wrap(observations))

    for (percentage: Int in observations.indices) {
      val longitude: Double = -180.0 + (percentage + 0.5) * 360.0 / observations.size
      assertEquals((percentage * 255 + 50) / 100, source.sample(latDeg = 0.0, lonDeg = longitude))
    }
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
