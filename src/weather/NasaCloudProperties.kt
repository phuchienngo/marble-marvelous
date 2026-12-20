package com.phuchienngo.marblemarvelous.weather

import java.io.File
import java.io.OutputStream
import kotlin.math.floor

internal object NasaCloudProperties {
  enum class Product(val layer: String, val paletteAsset: String) {
    HEIGHT("MODIS_Aqua_Cloud_Top_Height_Day", "weather/cloud_top_height.txt"),
    OPTICAL_THICKNESS("MODIS_Aqua_Cloud_Optical_Thickness", "weather/cloud_optical_thickness.txt")
  }

  class Palette(lines: List<String>) {
    private val entries: Map<Int, Int> = buildMap colors@{
      for (line: String in lines) {
        if (line.isBlank() || line.startsWith("#")) {
          continue
        }
        val separator: Int = line.indexOf(' ')
        put(line.substring(0, separator).toInt(16), line.substring(separator + 1).toInt())
      }
      return@colors
    }

    // Zero marks missing data. Encoded value 1 is a valid physical zero.
    fun decode(argb: Int): Int {
      if (argb.ushr(24) != 255) {
        return 0
      }
      return entries[argb and 0xFFFFFF] ?: 0
    }
  }

  const val WIDTH: Int = 2048
  const val HEIGHT: Int = 1024
  const val FACE_SIZE: Int = 512
  const val CHANNELS: Int = 4
  const val FACE_BYTES: Int = NasaClouds.FACE_COUNT * FACE_SIZE * FACE_SIZE * CHANNELS

  fun cacheFile(directory: File): File = File(directory, "nasa-cloud-properties-v1.rgba")

  fun writeFace(
    faceIndex: Int,
    height: ByteArray?,
    thickness: ByteArray?,
    output: OutputStream
  ) {
    val row: ByteArray = ByteArray(FACE_SIZE * CHANNELS)
    for (y: Int in 0 until FACE_SIZE) {
      NasaClouds.forEachFaceRowSample(faceIndex, y, FACE_SIZE) sample@{ x: Int, lat: Double, lon: Double ->
        val sourceX: Int = floor((lon + 180.0) * WIDTH / 360.0).toInt().mod(WIDTH)
        val sourceY: Int = floor((90.0 - lat) * HEIGHT / 180.0).toInt().coerceIn(0, HEIGHT - 1)
        val source: Int = sourceY * WIDTH + sourceX
        writeMeasurement(row, x * CHANNELS, height?.get(source) ?: 0)
        writeMeasurement(row, x * CHANNELS + 2, thickness?.get(source) ?: 0)
        return@sample
      }
      output.write(row)
    }
  }

  // RG and BA are (value * validity, validity) pairs. Hardware filtering
  // preserves the measured value across missing texels when divided by validity.
  internal fun writeMeasurement(row: ByteArray, offset: Int, encoded: Byte) {
    val value: Int = encoded.toInt() and 0xFF
    if (value == 0) {
      row[offset] = 0
      row[offset + 1] = 0
      return
    }
    row[offset] = ((value - 1) * 255 / 254).toByte()
    row[offset + 1] = 255.toByte()
  }
}
