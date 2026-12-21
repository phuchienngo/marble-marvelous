package com.phuchienngo.marblemarvelous.weather

import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONException
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.URI
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import java.time.format.ResolverStyle
import java.util.Locale
import java.util.zip.GZIPOutputStream
import javax.net.ssl.HttpsURLConnection

internal object GoogleClouds {
  private const val TAG: String = "GoogleClouds"
  private const val MANIFEST: String = "https://mw1.google.com/mw-weather/clouds-cubemap/root.json"
  private const val CDN: String = "https://mw1.gstatic.com/mw-weather/clouds-cubemap/"
  private const val CACHE_PREFIX: String = "google-clouds-"
  private const val CACHE_SUFFIX: String = ".r8.gz"
  private const val NETWORK_TIMEOUT_MS: Int = 5_000
  private const val REFRESH_TIMEOUT_MS: Long = 75_000L
  private const val MAX_MANIFEST_BYTES: Int = 1024
  private const val TILE_SIZE: Int = 256
  private const val TILES_PER_SIDE: Int = 4
  private const val DDS_HEADER_BYTES: Int = 128
  private const val BLOCK_SIZE: Int = 4
  private const val BLOCK_BYTES: Int = 8
  private const val BLOCKS_PER_ROW: Int = TILE_SIZE / BLOCK_SIZE
  private const val DDS_BYTES: Int = DDS_HEADER_BYTES + BLOCKS_PER_ROW * BLOCKS_PER_ROW * BLOCK_BYTES
  private const val DDS_MAGIC: Int = 0x20534444
  private const val DXT1: Int = 0x31545844
  internal const val FACE_SIZE: Int = TILE_SIZE * TILES_PER_SIDE
  private const val FACE_BYTES: Int = FACE_SIZE * FACE_SIZE
  private val maximumAge: Duration = Duration.ofHours(8)
  private val snapshotFormat: DateTimeFormatter =
    DateTimeFormatter.ofPattern("uuuuMMdd_HHmm", Locale.ROOT).withResolverStyle(ResolverStyle.STRICT)
  private val manifestPath: Regex = Regex("""https?://mw1\.gstatic\.com/mw-weather/clouds-cubemap/(\d{8}_\d{4})/""")

  suspend fun refresh(directory: File): File? {
    return withTimeoutOrNull(REFRESH_TIMEOUT_MS) refreshFeed@{
      return@refreshFeed withContext(Dispatchers.IO) fetchClouds@{
        try {
          return@fetchClouds refreshSnapshot(directory)
        } catch (failure: IOException) {
          Log.w(TAG, "Google cloud feed unavailable", failure)
        } catch (failure: JSONException) {
          Log.w(TAG, "Invalid Google cloud manifest", failure)
        }
        return@fetchClouds null
      }
    }
  }

  private suspend fun refreshSnapshot(directory: File): File? {
    val manifest: JSONObject = JSONObject(String(download(MANIFEST, MAX_MANIFEST_BYTES), Charsets.UTF_8))
    val version: String? = readFreshVersion(manifest.optString("baseUrl"), Instant.now())
    if (version == null) {
      Log.i(TAG, "Google cloud manifest has no fresh snapshot")
      return null
    }
    val date: LocalDate = LocalDateTime.parse(version, snapshotFormat).toLocalDate()
    val destination: File = File(directory, "$CACHE_PREFIX$version$CACHE_SUFFIX")
    if (NasaClouds.isCacheCurrent(destination, date, FACE_BYTES * NasaClouds.FACE_COUNT)) {
      return destination
    }
    val temporary: File = File(directory, "google-clouds.tmp")
    try {
      writeFaces(temporary, version, date)
      currentCoroutineContext().ensureActive()
      if (!temporary.renameTo(destination)) {
        throw IOException("Could not publish the Google cloud cache")
      }
      for (file in directory.listFiles().orEmpty()) {
        if (file != destination && file.name.startsWith(CACHE_PREFIX) && file.name.endsWith(CACHE_SUFFIX)) {
          file.delete()
        }
      }
      Log.i(TAG, "Cached Google clouds for $version UTC")
      return destination
    } finally {
      temporary.delete()
    }
  }

  private suspend fun writeFaces(temporary: File, version: String, date: LocalDate) {
    val face: ByteArray = ByteArray(FACE_BYTES)
    FileOutputStream(temporary).use cacheFile@{ file: FileOutputStream ->
      GZIPOutputStream(file).use cacheData@{ output: GZIPOutputStream ->
        output.write(date.toString().toByteArray(Charsets.US_ASCII))
        for (faceIndex in 0 until NasaClouds.FACE_COUNT) {
          downloadFace(version, faceIndex, face)
          output.write(face)
        }
        output.finish()
        file.fd.sync()
        return@cacheData
      }
      return@cacheFile
    }
  }

  private suspend fun downloadFace(version: String, faceIndex: Int, face: ByteArray) {
    for (row in 0 until TILES_PER_SIDE) {
      coroutineScope tileRow@{
        (0 until TILES_PER_SIDE).map tileColumn@{ column: Int ->
          return@tileColumn async tile@{
            val url: String = "$CDN$version/${faceIndex}_2_${column}_$row.dds"
            decodeTile(download(url, DDS_BYTES), face, column * TILE_SIZE, row * TILE_SIZE)
            return@tile
          }
        }.awaitAll()
        return@tileRow
      }
    }
  }

  private fun download(url: String, maximumBytes: Int): ByteArray {
    val connection: HttpsURLConnection = URI(url).toURL().openConnection() as HttpsURLConnection
    connection.connectTimeout = NETWORK_TIMEOUT_MS
    connection.readTimeout = NETWORK_TIMEOUT_MS
    connection.instanceFollowRedirects = false
    try {
      if (connection.responseCode != HttpsURLConnection.HTTP_OK) {
        throw IOException("Google cloud request returned HTTP ${connection.responseCode}")
      }
      return connection.inputStream.use response@{ input: InputStream ->
        val data: ByteArray = input.readNBytes(maximumBytes + 1)
        if (data.size > maximumBytes) {
          throw IOException("Google cloud response exceeds its expected size")
        }
        return@response data
      }
    } finally {
      connection.disconnect()
    }
  }

  internal fun readFreshVersion(baseUrl: String, now: Instant): String? {
    val version: String = manifestPath.matchEntire(baseUrl)?.groupValues?.get(1) ?: return null
    return if (isFresh(version, now)) {
      version
    } else {
      null
    }
  }

  fun isFreshCache(file: File, now: Instant): Boolean =
    isFresh(file.name.removePrefix(CACHE_PREFIX).removeSuffix(CACHE_SUFFIX), now)

  private fun isFresh(version: String, now: Instant): Boolean {
    val snapshot: Instant = try {
      LocalDateTime.parse(version, snapshotFormat).toInstant(ZoneOffset.UTC)
    } catch (_: DateTimeParseException) {
      return false
    }
    return !snapshot.isAfter(now) && Duration.between(snapshot, now) < maximumAge
  }

  // Decode only red, the channel used by the cloud shader.
  internal fun decodeTile(tile: ByteArray, face: ByteArray, x: Int, y: Int) {
    val data: ByteBuffer = ByteBuffer.wrap(tile).order(ByteOrder.LITTLE_ENDIAN)
    if (tile.size != DDS_BYTES || data.getInt(0) != DDS_MAGIC || data.getInt(4) != DDS_HEADER_BYTES - Int.SIZE_BYTES ||
      data.getInt(12) != TILE_SIZE || data.getInt(16) != TILE_SIZE || (data.getInt(80) and 4) == 0 || data.getInt(84) != DXT1
    ) {
      throw IOException("Invalid Google cloud DDS tile")
    }
    data.position(DDS_HEADER_BYTES)
    val palette: IntArray = IntArray(4)
    for (blockY in 0 until BLOCKS_PER_ROW) {
      for (blockX in 0 until BLOCKS_PER_ROW) {
        decodeBlock(data, palette, face, (y + blockY * BLOCK_SIZE) * FACE_SIZE + x + blockX * BLOCK_SIZE)
      }
    }
  }

  private fun decodeBlock(data: ByteBuffer, palette: IntArray, face: ByteArray, offset: Int) {
    val first: Int = data.short.toInt() and 0xffff
    val second: Int = data.short.toInt() and 0xffff
    val firstRed: Int = expandRed(first)
    val secondRed: Int = expandRed(second)
    palette[0] = firstRed
    palette[1] = secondRed
    if (first > second) {
      palette[2] = (2 * firstRed + secondRed) / 3
      palette[3] = (firstRed + 2 * secondRed) / 3
    } else {
      palette[2] = (firstRed + secondRed) / 2
      palette[3] = 0
    }
    var indices: Int = data.int
    for (row in 0 until BLOCK_SIZE) {
      for (column in 0 until BLOCK_SIZE) {
        face[offset + row * FACE_SIZE + column] = palette[indices and 3].toByte()
        indices = indices ushr 2
      }
    }
  }

  private fun expandRed(rgb565: Int): Int {
    val red: Int = rgb565 ushr 11
    return (red shl 3) or (red ushr 2)
  }
}
