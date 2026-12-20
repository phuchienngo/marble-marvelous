package com.phuchienngo.marblemarvelous.weather

import java.io.File
import java.io.DataInputStream
import java.io.IOException
import java.io.OutputStream
import java.nio.ByteBuffer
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
  const val PACKED_BYTES: Int = FACE_BYTES / 2
  private const val ROW_BYTES: Int = FACE_SIZE * CHANNELS
  private const val ROWS_PER_GROUP: Int = 64
  private const val PLANE_BYTES: Int = FACE_SIZE * ROWS_PER_GROUP
  private const val PACKED_GROUP_BYTES: Int = 2 * PLANE_BYTES
  private const val GROUPS_PER_FACE: Int = FACE_SIZE / ROWS_PER_GROUP
  val PACKED_HEADER: ByteArray = byteArrayOf('N'.code.toByte(), 'C'.code.toByte(), 'P'.code.toByte(), 2)

  fun cacheFile(directory: File): File = File(directory, "nasa-cloud-properties-v1.rgba")

  fun writePackedFace(
    faceIndex: Int,
    height: ByteBuffer?,
    thickness: ByteBuffer?,
    output: OutputStream
  ) {
    val group: ByteArray = ByteArray(PACKED_GROUP_BYTES)
    for (groupIndex: Int in 0 until GROUPS_PER_FACE) {
      for (row: Int in 0 until ROWS_PER_GROUP) {
        val y: Int = groupIndex * ROWS_PER_GROUP + row
        val rowOffset: Int = row * FACE_SIZE
        NasaClouds.forEachFaceRowSample(faceIndex, y, FACE_SIZE) sample@{ x: Int, lat: Double, lon: Double ->
          val sourceX: Int = floor((lon + 180.0) * WIDTH / 360.0).toInt().mod(WIDTH)
          val sourceY: Int = floor((90.0 - lat) * HEIGHT / 180.0).toInt().coerceIn(0, HEIGHT - 1)
          val source: Int = sourceY * WIDTH + sourceX
          val offset: Int = rowOffset + x
          group[offset] = height?.get(source) ?: 0
          group[PLANE_BYTES + offset] = thickness?.get(source) ?: 0
          return@sample
        }
      }
      output.write(group)
    }
  }

  fun packLegacyFace(input: DataInputStream, output: OutputStream) {
    val row: ByteArray = ByteArray(ROW_BYTES)
    val group: ByteArray = ByteArray(PACKED_GROUP_BYTES)
    for (groupIndex: Int in 0 until GROUPS_PER_FACE) {
      for (rowIndex: Int in 0 until ROWS_PER_GROUP) {
        input.readFully(row)
        val rowOffset: Int = rowIndex * FACE_SIZE
        for (x: Int in 0 until FACE_SIZE) {
          val offset: Int = rowOffset + x
          group[offset] = encodeMeasurement(row, x * CHANNELS)
          group[PLANE_BYTES + offset] = encodeMeasurement(row, x * CHANNELS + 2)
        }
      }
      output.write(group)
    }
  }

  class PackedFaceReader(private val input: DataInputStream) {
    private val row: ByteArray = ByteArray(ROW_BYTES)
    private val group: ByteArray = ByteArray(PACKED_GROUP_BYTES)

    fun readFace(output: ByteBuffer) {
      for (groupIndex: Int in 0 until GROUPS_PER_FACE) {
        input.readFully(group)
        for (rowIndex: Int in 0 until ROWS_PER_GROUP) {
          val rowOffset: Int = rowIndex * FACE_SIZE
          for (x: Int in 0 until FACE_SIZE) {
            val offset: Int = rowOffset + x
            writeMeasurement(row, x * CHANNELS, group[offset])
            writeMeasurement(row, x * CHANNELS + 2, group[PLANE_BYTES + offset])
          }
          output.put(row)
        }
      }
    }
  }

  private fun encodeMeasurement(row: ByteArray, offset: Int): Byte {
    val value: Int = row[offset].toInt() and 0xFF
    val validity: Int = row[offset + 1].toInt() and 0xFF
    return when {
      value == 0 && validity == 0 -> 0
      validity == 255 && value <= 253 -> (value + 1).toByte()
      validity == 255 && value == 255 -> 255.toByte()
      else -> throw IOException("The legacy cloud property value cannot be packed losslessly")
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
