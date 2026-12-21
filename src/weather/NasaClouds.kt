package com.phuchienngo.marblemarvelous.weather

import android.content.Context
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.BufferedInputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.URI
import java.nio.ByteBuffer
import java.nio.channels.Channels
import java.nio.channels.ReadableByteChannel
import java.nio.file.Files
import java.nio.file.StandardOpenOption
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import javax.net.ssl.HttpsURLConnection
import kotlin.coroutines.CoroutineContext
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sign
import kotlin.math.sqrt
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/** Builds one cache containing all six R8 cloud faces from NASA GIBS MODIS imagery. */
internal class NasaClouds {
  private val generationMutex: Mutex = Mutex()

  @Volatile
  var cloudRevision: Int = 0
    private set

  suspend fun generateCubeFaces(context: Context) {
    publishCache coverage@{
      return@coverage generateCubeFacesOnce(context)
    }
  }

  suspend fun generateCloudProperties(context: Context) {
    publishCache properties@{
      return@properties generateCloudPropertiesOnce(context)
    }
  }

  private suspend fun publishCache(generate: suspend () -> Boolean) {
    withContext(Dispatchers.IO) publish@{
      generationMutex.withLock update@{
        // Record a published file before cancellation can interrupt the caller.
        if (generate()) {
          cloudRevision++
        }
        return@update
      }
      return@publish
    }
  }

  private suspend fun generateCloudPropertiesOnce(context: Context): Boolean {
    val directory: File = context.cacheDir
    val date: LocalDate = latestCompleteDate(LocalDate.now(ZoneOffset.UTC))
    val destination: File = NasaCloudProperties.cacheFile(directory)
    if (!isCacheCurrent(directory, date)) {
      return false
    }
    if (isCacheCurrent(destination, date, NasaCloudProperties.FACE_BYTES)) {
      packCurrentProperties(destination, date)
      return false
    }
    val size: Int = NasaCloudProperties.WIDTH * NasaCloudProperties.HEIGHT
    val plane: ByteArray = ByteArray(NasaCloudProperties.PLANE_BYTES)
    return replaceCacheFile(destination, smallerThan = null) stageProperties@{ temporary: File ->
      NasaCloudPropertyCache.start(temporary, date)
      return@stageProperties NasaRaster(size).use propertyGrid@{ grid: NasaRaster ->
        val heightBytes: Int =
          writePropertyMember(context, date, NasaCloudProperties.Product.HEIGHT, grid.bytes, plane, temporary)
        val thicknessBytes: Int =
          writePropertyMember(context, date, NasaCloudProperties.Product.OPTICAL_THICKNESS, grid.bytes, plane, temporary)
        if (heightBytes == 0 && thicknessBytes == 0) {
          return@propertyGrid false
        }
        NasaCloudPropertyCache.finish(temporary, heightBytes, thicknessBytes)
        return@propertyGrid true
      }
    }
  }

  private suspend fun writePropertyMember(
    context: Context,
    date: LocalDate,
    property: NasaCloudProperties.Product,
    grid: ByteBuffer,
    plane: ByteArray,
    destination: File
  ): Int {
    val observations: ByteBuffer = downloadProperty(context, date, property, grid) ?: return 0
    val start: Long = destination.length()
    Files.newOutputStream(destination.toPath(), StandardOpenOption.APPEND).use writeMember@{ file: OutputStream ->
      CacheGzipOutputStream(file).use projectFaces@{ output: GZIPOutputStream ->
        for (faceIndex: Int in FACES.indices) {
          currentCoroutineContext().ensureActive()
          NasaCloudProperties.writeProjectedFace(faceIndex, observations, plane, output)
        }
        return@projectFaces
      }
      return@writeMember
    }
    return Math.toIntExact(destination.length() - start)
  }

  private suspend fun downloadProperty(
    context: Context,
    date: LocalDate,
    property: NasaCloudProperties.Product,
    result: ByteBuffer
  ): ByteBuffer? {
    val width: Int = NasaCloudProperties.WIDTH
    val height: Int = NasaCloudProperties.HEIGHT
    val palette: NasaCloudProperties.Palette = NasaCloudProperties.Palette(
      context.assets.open(property.paletteAsset).use palette@{ input: InputStream ->
        return@palette input.readBytes()
      }
    )
    val scope: CoroutineContext = currentCoroutineContext()
    val success: Boolean = downloadCloudImage(context, date, property.layer, width, height) decode@{ file: File ->
      return@decode NasaCloudImageRows.read(file, width, height, null) row@{ y: Int, pixels: IntArray ->
        scope.ensureActive()
        for (x: Int in pixels.indices) {
          result.put(y * width + x, palette.decode(pixels[x]).toByte())
        }
        return@row
      }
    }
    if (!success) {
      return null
    }
    var measurements: Int = 0
    for (pixel: Int in 0 until result.limit()) {
      if (result.get(pixel).toInt() != 0) {
        measurements++
      }
    }
    Log.i(TAG, "Decoded ${property.layer} for $date ($measurements pixels)")
    return if (measurements == 0) {
      null
    } else {
      result
    }
  }

  private suspend fun generateCubeFacesOnce(context: Context): Boolean {
    File(context.cacheDir, TEMP_IMAGE_NAME).delete()
    val observationDate: LocalDate = latestCompleteDate(LocalDate.now(ZoneOffset.UTC))
    if (isCacheCurrent(context.cacheDir, observationDate)) {
      compressRawCache(cacheFile(context.cacheDir), observationDate, CACHE_FACE_BYTES)
      Log.i(TAG, "Reusing complete NASA cloud cache for $observationDate")
      return false
    }
    return NasaRaster(NasaCloudCoverage.storageBytes(SOURCE_PIXEL_COUNT)).use grid@{ raster: NasaRaster ->
      val coverage: NasaCloudCoverage = NasaCloudCoverage(SOURCE_PIXEL_COUNT, raster.bytes)
      val journal: File = File(context.cacheDir, COVERAGE_JOURNAL_NAME)
      return@grid CloudObservationMerge(coverage, journal).use merge@{ observations: CloudObservationMerge ->
        return@merge generateCoverage(context, observationDate, observations)
      }
    }
  }

  private suspend fun generateCoverage(
    context: Context,
    observationDate: LocalDate,
    observations: CloudObservationMerge
  ): Boolean {
    var coveredPixels = 0

    dates@ for (daysAgo: Long in 0L..MAX_LOOKBACK_DAYS) {
      val date: LocalDate = observationDate.minusDays(daysAgo)
      for (layer: String in CLOUD_LAYERS) {
        currentCoroutineContext().ensureActive()
        val scope: CoroutineContext = currentCoroutineContext()
        val success: Boolean = downloadCloudImage(context, date, layer, SOURCE_WIDTH, SOURCE_HEIGHT) decode@{ file: File ->
          return@decode observations.readImage image@{ rollback: () -> Unit ->
            return@image NasaCloudImageRows.read(file, SOURCE_WIDTH, SOURCE_HEIGHT, rollback) row@{ y: Int, pixels: IntArray ->
              scope.ensureActive()
              observations.mergeRow(pixels, y * SOURCE_WIDTH)
              return@row
            }
          }
        }
        if (!success) {
          continue
        }
        coveredPixels += observations.commit()
        Log.i(TAG, "Merged $layer for $date (${coveragePercent(coveredPixels)}% coverage)")
        if (hasCoverage(coveredPixels, TARGET_COVERAGE_PERMILLE)) {
          break@dates
        }
      }
    }

    if (!hasCoverage(coveredPixels, MINIMUM_COVERAGE_PERMILLE)) {
      Log.w(TAG, "NASA cloud coverage too sparse: ${coveragePercent(coveredPixels)}%")
      return false
    }
    if (!fillMissingPixels(observations.coverage, SOURCE_WIDTH, SOURCE_HEIGHT)) {
      Log.w(TAG, "NASA cloud image contains no usable pixels")
      return false
    }

    val source: EquirectangularCloudSource =
      EquirectangularCloudSource(
        width = SOURCE_WIDTH,
        height = SOURCE_HEIGHT,
        encodedClouds = observations.coverage
      )
    if (!writeCache(context.cacheDir, observationDate, source)) {
      return false
    }
    deleteLegacyFaces(context.cacheDir)
    return true
  }

  private suspend fun downloadCloudImage(
    context: Context,
    date: LocalDate,
    layer: String,
    width: Int,
    height: Int,
    decode: (File) -> Boolean
  ): Boolean {
    val uri: URI = cloudImageUri(date, layer, width, height)
    val temporary: File = File(context.cacheDir, TEMP_IMAGE_NAME)
    try {
      for (attempt: Int in 0 until DOWNLOAD_ATTEMPTS) {
        if (attempt > 0) {
          delay(DOWNLOAD_RETRY_DELAY)
        }
        when (downloadCloudImageOnce(uri, date, layer, attempt, temporary, decode)) {
          CloudImageAttempt.COMPLETE -> return true
          CloudImageAttempt.REJECTED -> return false
          CloudImageAttempt.RETRY -> continue
        }
      }
      return false
    } finally {
      temporary.delete()
    }
  }

  private suspend fun downloadCloudImageOnce(
    uri: URI,
    date: LocalDate,
    layer: String,
    attempt: Int,
    destination: File,
    decode: (File) -> Boolean
  ): CloudImageAttempt {
    var connection: HttpsURLConnection? = null
    try {
      connection = uri.toURL().openConnection() as HttpsURLConnection
      connection.connectTimeout = HTTP_TIMEOUT_MILLIS
      connection.readTimeout = HTTP_TIMEOUT_MILLIS
      connection.requestMethod = HTTP_GET_METHOD
      val statusCode: Int = connection.responseCode
      if (statusCode !in SUCCESS_STATUS_RANGE) {
        Log.w(TAG, "$layer for $date -> HTTP $statusCode (attempt ${attempt + 1})")
        return if (isRetriableStatusCode(statusCode)) {
          CloudImageAttempt.RETRY
        } else {
          CloudImageAttempt.REJECTED
        }
      }
      connection.inputStream.use download@{ input: InputStream ->
        destination.outputStream().use store@{ output: OutputStream ->
          val chunk: ByteArray = ByteArray(CACHE_COPY_BUFFER_BYTES)
          var total: Long = 0
          while (true) {
            currentCoroutineContext().ensureActive()
            val read: Int = input.read(chunk)
            if (read < 0) {
              break
            }
            total += read
            if (total > MAX_CLOUD_DOWNLOAD_BYTES) {
              throw IOException("NASA image exceeds the maximum download size")
            }
            output.write(chunk, 0, read)
          }
          return@store
        }
        return@download
      }
      if (!decode(destination)) {
        Log.w(TAG, "NASA returned an invalid image for $layer on $date")
        return CloudImageAttempt.REJECTED
      }
      return CloudImageAttempt.COMPLETE
    } catch (cancelled: CancellationException) {
      throw cancelled
    } catch (e: Exception) {
      Log.e(TAG, "Failed downloading $layer for $date (attempt ${attempt + 1})", e)
      return CloudImageAttempt.RETRY
    } finally {
      connection?.disconnect()
    }
  }

  private suspend fun writeCache(
    directory: File,
    date: LocalDate,
    source: EquirectangularCloudSource
  ): Boolean {
    val rows: Array<ByteArray> = Array(FEATHER_ROW_COUNT) allocateRow@{ _: Int ->
      return@allocateRow ByteArray(FACE)
    }
    val smoothedRow: ByteArray = ByteArray(FACE)
    return writeCacheFile(cacheFile(directory), date, packedProperties = false, smallerThan = null) writeFace@{ faceIndex: Int, output: OutputStream ->
      writeSmoothedRawFace(faceIndex, source, rows, smoothedRow, output)
      return@writeFace
    }
  }

  private suspend fun writeCacheFile(
    destination: File,
    date: LocalDate,
    packedProperties: Boolean,
    smallerThan: Long?,
    writeFace: (Int, OutputStream) -> Unit
  ): Boolean = replaceCacheFile(destination, smallerThan) writeCache@{ temporary: File ->
    FileOutputStream(temporary).use writeFile@{ file: FileOutputStream ->
      if (packedProperties) {
        file.write(NasaCloudProperties.PACKED_HEADER)
      }
      CacheGzipOutputStream(file).use writeFaces@{ outputStream: GZIPOutputStream ->
        outputStream.write(date.toString().toByteArray(Charsets.US_ASCII))
        for (faceIndex: Int in FACES.indices) {
          currentCoroutineContext().ensureActive()
          writeFace(faceIndex, outputStream)
        }
        outputStream.finish()
        file.fd.sync()
        return@writeFaces
      }
      return@writeFile
    }
    return@writeCache true
  }

  private suspend fun replaceCacheFile(
    destination: File,
    smallerThan: Long?,
    write: suspend (File) -> Boolean
  ): Boolean {
    val temporary: File = File(destination.parentFile, destination.name + ".tmp")
    return try {
      if (!write(temporary)) {
        return false
      }
      currentCoroutineContext().ensureActive()
      // Readers see the old file or the complete replacement.
      (smallerThan == null || temporary.length() < smallerThan) && temporary.renameTo(destination)
    } catch (cancelled: CancellationException) {
      throw cancelled
    } catch (e: Exception) {
      Log.e(TAG, "Failed writing $destination", e)
      false
    } finally {
      temporary.delete()
    }
  }

  private suspend fun compressRawCache(file: File, date: LocalDate, faceBytes: Int) {
    val originalLength: Long = CACHE_HEADER_BYTES.toLong() + faceBytes
    if (file.length() != originalLength) {
      return
    }
    try {
      DataInputStream(FileInputStream(file).buffered()).use rawCache@{ input: DataInputStream ->
        val firstByte: Int = input.read()
        if (firstByte == GZIP_HEADER_FIRST_BYTE || firstByte < 0) {
          return@rawCache
        }
        input.skipNBytes((CACHE_HEADER_BYTES - 1).toLong())
        val scratch: ByteArray = ByteArray(CACHE_COPY_BUFFER_BYTES)
        val compressed: Boolean = writeCacheFile(file, date, packedProperties = false, smallerThan = null) writeFace@{ _: Int, output: OutputStream ->
          var remaining: Int = faceBytes / FACE_COUNT
          while (remaining > 0) {
            val count: Int = minOf(remaining, scratch.size)
            input.readFully(scratch, 0, count)
            output.write(scratch, 0, count)
            remaining -= count
          }
          return@writeFace
        }
        if (compressed) {
          Log.i(TAG, "Compressed NASA cache ${file.name} from $originalLength to ${file.length()} bytes")
        }
        return@rawCache
      }
    } catch (failure: IOException) {
      Log.w(TAG, "Could not open NASA cache for compression", failure)
    }
  }

  private suspend fun packCurrentProperties(file: File, date: LocalDate) {
    val originalBytes: Long = file.length()
    try {
      readCacheContents(file) legacy@{ input: DataInputStream, rawLength: Long?, packed: Boolean ->
        if (packed || !hasExpectedLength(rawLength, NasaCloudProperties.FACE_BYTES) || readObservationDate(input) != date) {
          return@legacy
        }
        val migrated: Boolean =
          writeCacheFile(file, date, packedProperties = true, smallerThan = originalBytes) writeFace@{ face: Int, output: OutputStream ->
            NasaCloudProperties.packLegacyFace(input, output)
            if (face == FACES.lastIndex && input.read() != -1) {
              throw IOException("Unexpected data after the NASA cloud property faces")
            }
            return@writeFace
          }
        if (migrated) {
          Log.i(TAG, "Packed NASA property cache from $originalBytes to ${file.length()} bytes")
        }
        return@legacy
      }
    } catch (failure: IOException) {
      Log.w(TAG, "Could not open the NASA property cache for packing", failure)
    }
  }

  private fun writeSmoothedRawFace(
    faceIndex: Int,
    source: EquirectangularCloudSource,
    rows: Array<ByteArray>,
    smoothedRow: ByteArray,
    outputStream: OutputStream
  ) {
    sampleCloudRow(faceIndex, 0, source, rows[0])
    sampleCloudRow(faceIndex, 1, source, rows[1])

    for (py: Int in 0 until FACE) {
      smoothCloudRows(
        previousRow = rows[maxOf(0, py - 1) % FEATHER_ROW_COUNT],
        currentRow = rows[py % FEATHER_ROW_COUNT],
        nextRow = rows[minOf(FACE - 1, py + 1) % FEATHER_ROW_COUNT],
        outputRow = smoothedRow
      )
      outputStream.write(smoothedRow)
      val nextY: Int = py + 2
      if (nextY < FACE) {
        sampleCloudRow(faceIndex, nextY, source, rows[nextY % FEATHER_ROW_COUNT])
      }
    }
  }

  private fun sampleCloudRow(
    faceIndex: Int,
    py: Int,
    source: EquirectangularCloudSource,
    row: ByteArray
  ) {
    forEachFaceRowSample(faceIndex, py, FACE) sample@{ x: Int, latitude: Double, longitude: Double ->
      row[x] = source.sample(latitude, longitude).toByte()
      return@sample
    }
  }

  internal class EquirectangularCloudSource(
    private val width: Int,
    private val height: Int,
    private val encodedClouds: NasaCloudCoverage
  ) {
    init {
      require(width > 0)
      require(height > 0)
      require(encodedClouds.size == width * height)
    }

    fun sample(
      latDeg: Double,
      lonDeg: Double
    ): Int {
      val sourceX: Double = (lonDeg + 180.0) / 360.0 * width - 0.5
      val sourceY: Double = (90.0 - latDeg.coerceIn(-90.0, 90.0)) / 180.0 * height - 0.5
      val wrappedX: Double = wrapHorizontal(sourceX, width)
      val clampedY: Double = sourceY.coerceIn(0.0, (height - 1).toDouble())
      val x0: Int = floor(wrappedX).toInt()
      val y0: Int = floor(clampedY).toInt()
      val x1: Int = (x0 + 1) % width
      val y1: Int = minOf(y0 + 1, height - 1)
      val xWeight: Double = wrappedX - x0
      val yWeight: Double = clampedY - y0

      val top: Double = lerp(valueAt(x0, y0), valueAt(x1, y0), xWeight)
      val bottom: Double = lerp(valueAt(x0, y1), valueAt(x1, y1), xWeight)
      return lerp(top, bottom, yWeight)
        .roundToInt()
        .coerceIn(0, MAX_CLOUD_BYTE)
    }

    private fun valueAt(
      x: Int,
      y: Int
    ): Double = COVERAGE_BY_OBSERVATION[encodedClouds[y * width + x].toInt()].toDouble()
  }

  internal class CloudObservationMerge(val coverage: NasaCloudCoverage, private val journal: File) : AutoCloseable {
    private var hasCommittedData: Boolean = false
    private var pendingCount: Int = 0
    private var pending: DataOutputStream? = null

    fun readImage(decode: (() -> Unit) -> Boolean): Boolean {
      var complete = false
      try {
        if (!decode(::rollback)) {
          return false
        }
        closeJournal()
        complete = true
        return true
      } finally {
        if (!complete) {
          rollback()
        }
      }
    }

    fun mergeRow(nasaPixels: IntArray, rowOffset: Int) {
      require(rowOffset >= 0)
      require(nasaPixels.size <= coverage.size - rowOffset)
      for (column: Int in nasaPixels.indices) {
        val destination: Int = rowOffset + column
        if (coverage[destination].toInt() != 0) {
          continue
        }
        val percentage: Int = decodeCloudPercentage(nasaPixels[column]) ?: continue
        val value: Int = percentage + ENCODED_OFFSET
        if (hasCommittedData) {
          // Later scanlines are staged only where earlier images left a gap.
          val output: DataOutputStream = pending ?: DataOutputStream(journal.outputStream().buffered())
          pending = output
          output.writeInt((destination shl Byte.SIZE_BITS) or value)
        } else {
          coverage[destination] = value.toByte()
        }
        pendingCount++
      }
    }

    fun commit(): Int {
      val count: Int = pendingCount
      if (hasCommittedData && count > 0) {
        DataInputStream(journal.inputStream().buffered()).use changes@{ input: DataInputStream ->
          repeat(count) applyMeasurement@{
            val entry: Int = input.readInt()
            coverage[entry ushr Byte.SIZE_BITS] = entry.toByte()
            return@applyMeasurement
          }
          return@changes
        }
      }
      hasCommittedData = hasCommittedData || count > 0
      pendingCount = 0
      journal.delete()
      return count
    }

    private fun closeJournal() {
      val output: DataOutputStream? = pending
      pending = null
      output?.close()
    }

    private fun rollback() {
      try {
        closeJournal()
      } finally {
        if (!hasCommittedData && pendingCount > 0) {
          coverage.clear()
        }
        pendingCount = 0
        journal.delete()
      }
    }

    override fun close() = rollback()
  }

  private enum class CloudImageAttempt {
    COMPLETE,
    REJECTED,
    RETRY
  }

  private class CacheGzipOutputStream(output: OutputStream) : GZIPOutputStream(output) {
    init {
      def.setLevel(8)
    }
  }

  internal class CacheFaceReader(input: DataInputStream, packedChannels: Int, private val faceBytes: Int) {
    private val channel: ReadableByteChannel = Channels.newChannel(input)
    private val packedReader: NasaCloudProperties.PackedFaceReader? = if (packedChannels > 0) {
      NasaCloudProperties.PackedFaceReader(input, packedChannels)
    } else {
      null
    }

    fun readFace(buffer: ByteBuffer) {
      require(buffer.remaining() >= faceBytes)
      val limit: Int = buffer.limit()
      buffer.limit(buffer.position() + faceBytes)
      try {
        readBlocks(buffer)
      } finally {
        buffer.limit(limit)
      }
    }

    fun readBlocks(buffer: ByteBuffer) {
      if (packedReader != null) {
        packedReader.readGroups(buffer)
        return
      }
      while (buffer.hasRemaining()) {
        if (channel.read(buffer) < 0) {
          throw EOFException("Incomplete cloud cache face")
        }
      }
    }
  }

  companion object {
    internal inline fun forEachFaceRowSample(
      faceIndex: Int,
      row: Int,
      size: Int,
      sample: (Int, Double, Double) -> Unit
    ) {
      val t: Double = 2.0 * (row + 0.5) / size - 1.0
      for (px: Int in 0 until size) {
        val s: Double = 2.0 * (px + 0.5) / size - 1.0
        var dx: Double
        var dy: Double
        var dz: Double
        when (faceIndex) {
          0 -> {
            dx = 1.0
            dy = -t
            dz = -s
          }

          1 -> {
            dx = -1.0
            dy = -t
            dz = s
          }

          2 -> {
            dx = s
            dy = 1.0
            dz = t
          }

          3 -> {
            dx = s
            dy = -1.0
            dz = -t
          }

          4 -> {
            dx = s
            dy = -t
            dz = 1.0
          }

          else -> {
            dx = -s
            dy = -t
            dz = -1.0
          }
        }
        val length: Double = sqrt(dx * dx + dy * dy + dz * dz)
        dx /= length
        dy /= length
        dz /= length
        val latDeg: Double = Math.toDegrees(asin(max(-1.0, min(1.0, dy))))
        var lonDeg: Double = Math.toDegrees(atan2(dx, dz))
        lonDeg = ((lonDeg + 180.0) % 360.0 + 360.0) % 360.0 - 180.0
        sample(px, latDeg, lonDeg)
      }
    }
    private const val TAG: String = "NasaClouds"
    private const val WMS_BASE_URL: String =
      "https://gibs.earthdata.nasa.gov/wms/epsg4326/best/wms.cgi"
    private const val SOURCE_WIDTH: Int = 4096
    private const val SOURCE_HEIGHT: Int = 2048
    private const val SOURCE_PIXEL_COUNT: Int = SOURCE_WIDTH * SOURCE_HEIGHT
    internal const val FACE: Int = 1024
    internal const val FACE_COUNT: Int = 6
    private const val CACHE_HEADER_BYTES: Int = 10
    internal const val CACHE_FACE_BYTES: Int = FACE_COUNT * FACE * FACE
    private const val CACHE_COPY_BUFFER_BYTES: Int = 8192
    private const val FEATHER_ROW_COUNT: Int = 3
    private const val GZIP_HEADER_FIRST_BYTE: Int = 0x1F
    private const val GZIP_HEADER_SECOND_BYTE: Int = 0x8B
    private const val MAX_LOOKBACK_DAYS: Long = 1L
    private const val TARGET_COVERAGE_PERMILLE: Int = 995
    private const val MINIMUM_COVERAGE_PERMILLE: Int = 950
    private const val COVERAGE_SCALE: Int = 1000

    private const val RAW_FACE_EXTENSION: String = ".r8"
    private const val CACHE_FILE_NAME: String = "nasa-clouds-v6.r8"
    private const val COVERAGE_JOURNAL_NAME: String = "nasa-coverage-pending.tmp"
    private const val DOWNLOAD_ATTEMPTS: Int = 3
    private val DOWNLOAD_RETRY_DELAY: Duration = 1.5.seconds
    private const val HTTP_TIMEOUT_MILLIS: Int = 20_000
    private const val MAX_CLOUD_DOWNLOAD_BYTES: Long = 64L * 1024 * 1024
    private const val TEMP_IMAGE_NAME: String = "nasa-image.png.tmp"
    private const val HTTP_GET_METHOD: String = "GET"
    private const val HTTP_REQUEST_TIMEOUT: Int = 408
    private const val HTTP_TOO_MANY_REQUESTS: Int = 429
    private val SUCCESS_STATUS_RANGE: IntRange = 200..299
    private val HTTP_SERVER_ERROR_RANGE: IntRange = 500..599

    private const val MAX_CLOUD_PERCENT: Int = 100
    private const val MAX_CLOUD_BYTE: Int = 255
    private const val PERCENT_ROUNDING: Int = MAX_CLOUD_PERCENT / 2
    private const val ENCODED_OFFSET: Int = 1
    // Store NASA's 101 coverage values and restore the same
    // 8-bit coverage before interpolating. Observation zero marks missing data.
    private val COVERAGE_BY_OBSERVATION: IntArray =
      IntArray(MAX_CLOUD_PERCENT + ENCODED_OFFSET + 1) coverageValue@{ encoded: Int ->
        if (encoded == 0) {
          return@coverageValue -1
        }
        val percentage: Int = encoded - ENCODED_OFFSET
        return@coverageValue (percentage * MAX_CLOUD_BYTE + PERCENT_ROUNDING) / MAX_CLOUD_PERCENT
      }
    private const val ALPHA_MASK: Int = 0xFF
    private const val RED_MASK: Int = 0xFF
    private const val GREEN_MASK: Int = 0xFF
    private const val BLUE_MASK: Int = 0xFF
    private const val ALPHA_SHIFT: Int = 24
    private const val RED_SHIFT: Int = 16
    private const val GREEN_SHIFT: Int = 8

    private const val CLOUD_HAZE_CUTOFF: Int = 8
    private const val CLOUD_FEATHER_CENTER_WEIGHT: Int = 4
    private const val CLOUD_FEATHER_MAX_WEIGHT: Int = 1
    private const val CLOUD_FEATHER_WEIGHT: Int =
      CLOUD_FEATHER_CENTER_WEIGHT + CLOUD_FEATHER_MAX_WEIGHT
    private const val CLOUD_FEATHER_ROUNDING: Int = CLOUD_FEATHER_WEIGHT / 2
    private const val CLOUD_EDGE_BOOST_DIVISOR: Int = 8

    private val CLOUD_LAYERS: Array<String> =
      arrayOf(
        "MODIS_Aqua_Cloud_Fraction_Day",
        "MODIS_Terra_Cloud_Fraction_Day",
        "MODIS_Aqua_Cloud_Fraction_Night",
        "MODIS_Terra_Cloud_Fraction_Night"
      )
    private val FACES: Array<String> = arrayOf("px", "nx", "py", "ny", "pz", "nz")
    private val LEGACY_RAW_FACE_VERSIONS: Array<String> =
      arrayOf("-nasa-v5", "-cl-v4", "-shape-v3", "-shape-v2")

    internal fun cloudImageUri(date: LocalDate, layer: String): URI =
      cloudImageUri(date, layer, SOURCE_WIDTH, SOURCE_HEIGHT)

    internal fun cloudImageUri(
      date: LocalDate,
      layer: String,
      width: Int,
      height: Int
    ): URI =
      URI.create(
        "$WMS_BASE_URL?SERVICE=WMS&REQUEST=GetMap&VERSION=1.1.1" +
          "&LAYERS=$layer&STYLES=default&FORMAT=image/png&TRANSPARENT=true" +
          "&SRS=EPSG:4326&BBOX=-180,-90,180,90" +
          "&WIDTH=$width&HEIGHT=$height&TIME=$date"
      )

    internal fun latestCompleteDate(currentUtcDate: LocalDate): LocalDate =
      currentUtcDate.minusDays(1)

    internal fun cacheFile(cacheDirectory: File): File = File(cacheDirectory, CACHE_FILE_NAME)

    internal fun isCacheCurrent(
      cacheDirectory: File,
      observationDate: LocalDate
    ): Boolean = isCacheCurrent(cacheFile(cacheDirectory), observationDate, CACHE_FACE_BYTES)

    internal fun isCacheCurrent(
      cacheFile: File,
      observationDate: LocalDate,
      faceBytes: Int
    ): Boolean =
      try {
        readCacheContents(cacheFile) currentCache@{ input: DataInputStream, rawLength: Long?, packed: Boolean ->
          if (packed && faceBytes != NasaCloudProperties.FACE_BYTES) {
            return@currentCache false
          }
          if (!hasExpectedLength(rawLength, faceBytes) || readObservationDate(input) != observationDate) {
            return@currentCache false
          }
          if (rawLength != null) {
            return@currentCache true
          }
          val storedBytes: Int = if (packed) {
            NasaCloudProperties.PACKED_BYTES
          } else {
            faceBytes
          }
          input.skipNBytes(storedBytes.toLong())
          return@currentCache input.read() == -1
        }
      } catch (_: IOException) {
        false
      }

    internal fun readCache(
      cacheFile: File,
      buffer: ByteBuffer,
      expectedDate: LocalDate?
    ): LocalDate? {
      val position: Int = buffer.position()
      require(buffer.remaining() % FACE_COUNT == 0)
      val faceBytes: Int = buffer.remaining() / FACE_COUNT
      val observation: LocalDate? = readCacheFaces(cacheFile, faceBytes, expectedDate) readFace@{ _: Int, reader: CacheFaceReader ->
        reader.readFace(buffer)
        return@readFace
      }
      if (observation == null) {
        buffer.position(position)
      }
      return observation
    }

    internal inline fun readCacheFaces(
      cacheFile: File,
      faceBytes: Int,
      expectedDate: LocalDate?,
      readFace: (Int, CacheFaceReader) -> Unit
    ): LocalDate? {
      return try {
        FileInputStream(cacheFile).use source@{ stream: FileInputStream ->
          return@source readCacheFaces(stream, faceBytes, expectedDate, null, readFace)
        }
      } catch (_: IOException) {
        null
      }
    }

    internal inline fun readCacheFaces(
      stream: FileInputStream,
      faceBytes: Int,
      expectedDate: LocalDate?,
      singleProduct: NasaCloudProperties.Product?,
      readFace: (Int, CacheFaceReader) -> Unit
    ): LocalDate? {
      return try {
        readCacheContents(stream, singleProduct) readFaces@{ input: DataInputStream, rawLength: Long?, packed: Boolean ->
          val totalBytes: Int = faceBytes * FACE_COUNT
          val packedChannels: Int = when {
            !packed -> 0
            singleProduct == null -> NasaCloudProperties.CHANNELS
            else -> NasaCloudProperties.MEASUREMENT_CHANNELS
          }
          val packedFaceBytes: Int = NasaCloudProperties.FACE_SIZE * NasaCloudProperties.FACE_SIZE * packedChannels
          if (!hasExpectedLength(rawLength, totalBytes) || (packed && faceBytes != packedFaceBytes)) {
            return@readFaces null
          }
          val date: LocalDate = readObservationDate(input) ?: return@readFaces null
          if (expectedDate != null && expectedDate != date) {
            return@readFaces null
          }
          val reader: CacheFaceReader = CacheFaceReader(input, packedChannels, faceBytes)
          for (face in 0 until FACE_COUNT) {
            readFace(face, reader)
          }
          if (input.read() != -1) {
            return@readFaces null
          }
          return@readFaces date
        }
      } catch (_: IOException) {
        null
      }
    }

    private inline fun <T> readCacheContents(
      file: File,
      read: (DataInputStream, Long?, Boolean) -> T
    ): T = FileInputStream(file).use source@{ stream: FileInputStream ->
      return@source readCacheContents(stream, null, read)
    }

    private inline fun <T> readCacheContents(
      stream: FileInputStream,
      singleProduct: NasaCloudProperties.Product?,
      read: (DataInputStream, Long?, Boolean) -> T
    ): T {
      stream.channel.position(0L)
      val rawLength: Long = stream.channel.size()
      // Each pass closes its decoder and leaves the cache snapshot open for the next pass.
      val source: InputStream = object : FilterInputStream(stream) {
        override fun close() = Unit
      }
      val buffered: BufferedInputStream = source.buffered()
      val header: ByteArray = NasaCloudProperties.PACKED_HEADER
      buffered.mark(header.size)
      val prefix: ByteArray = buffered.readNBytes(header.size)
      val split: Boolean = prefix.contentEquals(NasaCloudPropertyCache.MAGIC)
      if (split) {
        val payload: InputStream = NasaCloudPropertyCache.openPackedPayload(
          stream.channel, DataInputStream(buffered), singleProduct
        )
        return DataInputStream(payload).use splitProperties@{ input: DataInputStream ->
          return@splitProperties read(input, null, split)
        }
      }
      if (singleProduct != null) {
        throw IOException("Single-plane cloud textures require a split property cache")
      }
      val packed: Boolean = prefix.contentEquals(header)
      if (!packed) {
        buffered.reset()
      }
      val compressed: Boolean = packed || (
        prefix.size >= 2 && prefix[0] == GZIP_HEADER_FIRST_BYTE.toByte() && prefix[1] == GZIP_HEADER_SECOND_BYTE.toByte()
        )
      val content: InputStream = if (compressed) {
        GZIPInputStream(buffered)
      } else {
        buffered
      }
      return DataInputStream(content).use contents@{ input: DataInputStream ->
        return@contents read(input, if (compressed) {
          null
        } else {
          rawLength
        }, packed)
      }
    }

    private fun hasExpectedLength(rawLength: Long?, faceBytes: Int): Boolean =
      rawLength == null || rawLength == CACHE_HEADER_BYTES.toLong() + faceBytes

    private fun readObservationDate(input: DataInputStream): LocalDate? {
      val header: ByteArray = ByteArray(CACHE_HEADER_BYTES)
      input.readFully(header)
      return try {
        LocalDate.parse(String(header, Charsets.US_ASCII))
      } catch (_: java.time.format.DateTimeParseException) {
        null
      }
    }

    internal fun decodeCloudPercentage(argb: Int): Int? {
      val alpha: Int = (argb ushr ALPHA_SHIFT) and ALPHA_MASK
      if (alpha == 0) {
        return null
      }
      val red: Int = (argb ushr RED_SHIFT) and RED_MASK
      val green: Int = (argb ushr GREEN_SHIFT) and GREEN_MASK
      val blue: Int = argb and BLUE_MASK
      return when {
        red == 102 && green in 0..5 && blue == 119 -> green
        red == 183 && green in 15..20 && blue == 141 -> green - 9
        red == 0 && green in 0..6 && blue == 100 -> green + 12
        red == 0 && green in 0..5 && blue == 170 -> green + 19
        red == 0 && green in 0..5 && blue == 255 -> green + 25
        red in 0..6 && green == 136 && blue == 238 -> red + 31
        red in 0..5 && green == 80 && blue == 0 -> red + 38
        red in 0..5 && green == 136 && blue == 0 -> red + 44
        red in 0..6 && green == 220 && blue == 0 -> red + 50
        red == 255 && green == 255 && blue in 0..5 -> blue + 57
        red == 240 && green == 190 && blue in 64..69 -> blue - 1
        red == 187 && green == 136 && blue in 0..6 -> blue + 69
        red == 122 && green == 90 && blue in 3..8 -> blue + 73
        red == 110 && green == 0 && blue in 0..5 -> blue + 82
        red == 170 && green == 0 && blue in 0..6 -> blue + 88
        red == 255 && green == 0 && blue in 0..5 -> blue + 95
        else -> null
      }
    }

    internal fun fillMissingPixels(
      encodedClouds: NasaCloudCoverage,
      width: Int,
      height: Int
    ): Boolean {
      require(width > 0)
      require(height > 0)
      require(encodedClouds.size == width * height)

      var lastObservedRow: Int = -1
      for (row: Int in 0 until height) {
        val rowStart: Int = row * width
        fillRangeForward(encodedClouds, rowStart, rowStart + width, step = 1)
        fillRangeForward(encodedClouds, rowStart + width - 1, rowStart - 1, step = -1)

        // Horizontal filling leaves either a complete row or an empty row.
        if (encodedClouds[rowStart].toInt() == 0) {
          if (lastObservedRow >= 0) {
            copyCoverageRow(encodedClouds, width, lastObservedRow, row)
          }
          continue
        }
        if (lastObservedRow < 0) {
          for (leadingRow: Int in 0 until row) {
            copyCoverageRow(encodedClouds, width, row, leadingRow)
          }
        }
        lastObservedRow = row
      }
      return lastObservedRow >= 0
    }

    private fun copyCoverageRow(coverage: NasaCloudCoverage, width: Int, sourceRow: Int, targetRow: Int) {
      val source: Int = sourceRow * width
      val target: Int = targetRow * width
      for (column: Int in 0 until width) {
        coverage[target + column] = coverage[source + column]
      }
    }

    private fun fillRangeForward(
      values: NasaCloudCoverage,
      start: Int,
      endExclusive: Int,
      step: Int
    ) {
      var lastObserved: Byte = 0
      var index: Int = start
      while (
        (step > 0 && index < endExclusive) ||
          (step < 0 && index > endExclusive)
      ) {
        val value: Byte = values[index]
        if (value.toInt() == 0) {
          if (lastObserved.toInt() != 0) {
            values[index] = lastObserved
          }
        } else {
          lastObserved = value
        }
        index += step
      }
    }

    internal fun isRetriableStatusCode(statusCode: Int): Boolean =
      statusCode == HTTP_REQUEST_TIMEOUT ||
        statusCode == HTTP_TOO_MANY_REQUESTS ||
        statusCode in HTTP_SERVER_ERROR_RANGE

    internal fun smoothCloudRows(
      previousRow: ByteArray,
      currentRow: ByteArray,
      nextRow: ByteArray,
      outputRow: ByteArray
    ) {
      require(previousRow.size == currentRow.size)
      require(nextRow.size == currentRow.size)
      require(outputRow.size == currentRow.size)

      val rows: Array<ByteArray> = arrayOf(previousRow, currentRow, nextRow)
      for (x: Int in outputRow.indices) {
        val center: Int = currentRow[x].toInt() and MAX_CLOUD_BYTE
        val left: Int = maxOf(0, x - 1)
        val right: Int = minOf(outputRow.lastIndex, x + 1)
        var minimum: Int = center
        var maximum: Int = center
        for (row: ByteArray in rows) {
          val leftCloud: Int = row[left].toInt() and MAX_CLOUD_BYTE
          val middleCloud: Int = row[x].toInt() and MAX_CLOUD_BYTE
          val rightCloud: Int = row[right].toInt() and MAX_CLOUD_BYTE
          minimum = minOf(minimum, minOf(leftCloud, middleCloud, rightCloud))
          maximum = maxOf(maximum, maxOf(leftCloud, middleCloud, rightCloud))
        }
        outputRow[x] = shapeCloudValue(center, maximum, minimum).toByte()
      }
    }

    private fun hasCoverage(
      coveredPixels: Int,
      requiredPermille: Int
    ): Boolean =
      coveredPixels.toLong() * COVERAGE_SCALE >=
        SOURCE_PIXEL_COUNT.toLong() * requiredPermille

    private fun coveragePercent(coveredPixels: Int): Float =
      coveredPixels.toFloat() * MAX_CLOUD_PERCENT / SOURCE_PIXEL_COUNT

    private fun deleteLegacyFaces(cacheDirectory: File) {
      File(cacheDirectory, "nasa-cloud-date-v5.txt").delete()
      for (face: String in FACES) {
        for (version: String in LEGACY_RAW_FACE_VERSIONS) {
          File(cacheDirectory, face + version + RAW_FACE_EXTENSION).delete()
        }
      }
    }

    private fun wrapHorizontal(
      sourceX: Double,
      width: Int
    ): Double {
      val widthDouble: Double = width.toDouble()
      return ((sourceX % widthDouble) + widthDouble) % widthDouble
    }

    private fun shapeCloudValue(
      centerCloud: Int,
      maxCloud: Int,
      minCloud: Int
    ): Int {
      if (maxCloud <= CLOUD_HAZE_CUTOFF) {
        return 0
      }
      val featheredCloud: Int =
        (
            centerCloud * CLOUD_FEATHER_CENTER_WEIGHT +
              maxCloud * CLOUD_FEATHER_MAX_WEIGHT +
              CLOUD_FEATHER_ROUNDING
          ) / CLOUD_FEATHER_WEIGHT
      val edgeBoost: Int = (maxCloud - minCloud) / CLOUD_EDGE_BOOST_DIVISOR
      val clippedCloud: Int =
        (featheredCloud + edgeBoost - CLOUD_HAZE_CUTOFF).coerceAtLeast(0)
      return (clippedCloud * MAX_CLOUD_BYTE / (MAX_CLOUD_BYTE - CLOUD_HAZE_CUTOFF))
        .coerceIn(0, MAX_CLOUD_BYTE)
    }

    private fun lerp(
      start: Double,
      end: Double,
      amount: Double
    ): Double = start + (end - start) * amount
  }
}
