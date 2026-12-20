package com.phuchienngo.marblemarvelous.weather

import java.io.DataInputStream
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.nio.ByteBuffer
import kotlin.math.floor

internal object NasaCloudProperties {
  enum class Product(val layer: String, val paletteAsset: String) {
    HEIGHT("MODIS_Aqua_Cloud_Top_Height_Day", "weather/cloud_top_height.bin"),
    OPTICAL_THICKNESS("MODIS_Aqua_Cloud_Optical_Thickness", "weather/cloud_optical_thickness.bin")
  }

  // NASA GIBS v1.3 MODIS_VIIRS color maps. Four delta-coded planes store R, G, B and the bin midpoint.
  class Palette(planes: ByteArray) {
    private val entries: IntArray = IntArray(planes.size / Int.SIZE_BYTES)

    init {
      require(planes.size % Int.SIZE_BYTES == 0)
      for (channel: Int in 0 until Int.SIZE_BYTES) {
        var value: Int = 0
        for (index: Int in entries.indices) {
          value = (value + planes[channel * entries.size + index]) and 255
          entries[index] = (entries[index] shl Byte.SIZE_BITS) or value
        }
      }
      entries.sort()
    }

    // Zero marks missing data. Encoded value 1 is a valid physical zero.
    fun decode(argb: Int): Int {
      if (argb.ushr(24) != 255) {
        return 0
      }
      val key: Int = argb shl Byte.SIZE_BITS
      val index: Int = entries.binarySearch(key).inv()
      // Valid measurements have a nonzero low byte, so a color match follows its zero-valued key.
      return if (index in entries.indices && entries[index] ushr Byte.SIZE_BITS == key ushr Byte.SIZE_BITS) {
        entries[index] and 255
      } else {
        0
      }
    }
  }

  const val WIDTH: Int = 2048
  const val HEIGHT: Int = 1024
  const val FACE_SIZE: Int = 512
  const val MEASUREMENT_CHANNELS: Int = 2
  const val CHANNELS: Int = 2 * MEASUREMENT_CHANNELS
  const val FACE_BYTES: Int = NasaClouds.FACE_COUNT * FACE_SIZE * FACE_SIZE * CHANNELS
  const val PACKED_BYTES: Int = FACE_BYTES / 2
  private const val ROW_BYTES: Int = FACE_SIZE * CHANNELS
  private const val ROWS_PER_GROUP: Int = 64
  const val PLANE_BYTES: Int = FACE_SIZE * ROWS_PER_GROUP
  const val DECODED_GROUP_BYTES: Int = PLANE_BYTES * CHANNELS
  private const val PACKED_GROUP_BYTES: Int = 2 * PLANE_BYTES
  private const val GROUPS_PER_FACE: Int = FACE_SIZE / ROWS_PER_GROUP
  val PACKED_HEADER: ByteArray = byteArrayOf('N'.code.toByte(), 'C'.code.toByte(), 'P'.code.toByte(), 2)

  fun cacheFile(directory: File): File = File(directory, "nasa-cloud-properties-v1.rgba")

  fun writeProjectedFace(faceIndex: Int, observations: ByteBuffer, plane: ByteArray, output: OutputStream) {
    for (groupIndex: Int in 0 until GROUPS_PER_FACE) {
      projectPlane(faceIndex, groupIndex, observations, plane)
      output.write(plane)
    }
  }

  private fun projectPlane(faceIndex: Int, groupIndex: Int, observations: ByteBuffer, plane: ByteArray) {
    for (row: Int in 0 until ROWS_PER_GROUP) {
      val y: Int = groupIndex * ROWS_PER_GROUP + row
      val rowOffset: Int = row * FACE_SIZE
      NasaClouds.forEachFaceRowSample(faceIndex, y, FACE_SIZE) sample@{ x: Int, lat: Double, lon: Double ->
        val sourceX: Int = floor((lon + 180.0) * WIDTH / 360.0).toInt().mod(WIDTH)
        val sourceY: Int = floor((90.0 - lat) * HEIGHT / 180.0).toInt().coerceIn(0, HEIGHT - 1)
        plane[rowOffset + x] = observations.get(sourceY * WIDTH + sourceX)
        return@sample
      }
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

  class PackedFaceReader(private val input: DataInputStream, private val channels: Int) {
    private val row: ByteArray = ByteArray(FACE_SIZE * channels)
    private val group: ByteArray = ByteArray(PLANE_BYTES * channels / MEASUREMENT_CHANNELS)

    fun readGroups(output: ByteBuffer) {
      require(output.remaining() % (PLANE_BYTES * channels) == 0)
      while (output.hasRemaining()) {
        input.readFully(group)
        for (rowIndex: Int in 0 until ROWS_PER_GROUP) {
          decodeRow(rowIndex * FACE_SIZE)
          output.put(row)
        }
      }
    }

    private fun decodeRow(rowOffset: Int) {
      for (x: Int in 0 until FACE_SIZE) {
        val offset: Int = rowOffset + x
        writeMeasurement(row, x * channels, group[offset])
        if (channels == CHANNELS) {
          writeMeasurement(row, x * channels + MEASUREMENT_CHANNELS, group[PLANE_BYTES + offset])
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
