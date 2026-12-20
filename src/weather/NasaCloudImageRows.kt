package com.phuchienngo.marblemarvelous.weather

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import ar.com.hjg.pngj.ImageInfo
import ar.com.hjg.pngj.ImageLineInt
import ar.com.hjg.pngj.PngReader
import java.io.DataInputStream
import java.io.File
import java.io.IOException

internal object NasaCloudImageRows {
  fun read(
    file: File,
    width: Int,
    height: Int,
    rewind: (() -> Unit)?,
    consume: (Int, IntArray) -> Unit
  ): Boolean {
    if (readRgbaPng(file, width, height, consume)) {
      return true
    }
    rewind?.invoke()
    val options: BitmapFactory.Options = BitmapFactory.Options()
    options.inPreferredConfig = Bitmap.Config.ARGB_8888
    val bitmap: Bitmap = BitmapFactory.decodeFile(file.path, options) ?: return false
    try {
      if (bitmap.width != width || bitmap.height != height) {
        return false
      }
      val pixels: IntArray = IntArray(width)
      for (row: Int in 0 until height) {
        bitmap.getPixels(pixels, 0, width, 0, row, width, 1)
        consume(row, pixels)
      }
      return true
    } finally {
      bitmap.recycle()
    }
  }

  // NASA's RGBA downloads have no colour profile and use binary alpha.
  // Other encodings go through Android's decoder for the original colour handling.
  internal fun readRgbaPng(file: File, width: Int, height: Int, consume: (Int, IntArray) -> Unit): Boolean {
    if (!hasPlainPngHeader(file)) {
      return false
    }
    val reader: PngReader = PngReader(file)
    try {
      val info: ImageInfo = reader.imgInfo
      if (info.cols != width || info.rows != height || reader.isInterlaced ||
        info.bitDepth != 8 || !info.alpha || info.channels != 4
      ) {
        return false
      }
      val pixels: IntArray = IntArray(width)
      for (row: Int in 0 until height) {
        val samples: IntArray = (reader.readRow() as ImageLineInt).scanline
        if (!unpackRow(samples, pixels)) {
          return false
        }
        consume(row, pixels)
      }
      reader.end()
      return true
    } finally {
      reader.close()
    }
  }

  private fun unpackRow(samples: IntArray, pixels: IntArray): Boolean {
    for (x: Int in pixels.indices) {
      val at: Int = x * 4
      val alpha: Int = samples[at + 3]
      pixels[x] = when (alpha) {
        0 -> 0
        255 -> (alpha shl 24) or (samples[at] shl 16) or (samples[at + 1] shl 8) or samples[at + 2]
        else -> return false
      }
    }
    return true
  }

  private fun hasPlainPngHeader(file: File): Boolean {
    if (file.length() < FIRST_DATA_CHUNK_HEADER_BYTES) {
      return false
    }
    return try {
      DataInputStream(file.inputStream().buffered()).use header@{ input: DataInputStream ->
        if (input.readLong() != PNG_SIGNATURE || input.readInt() != IHDR_LENGTH || input.readInt() != IHDR) {
          return@header false
        }
        input.skipNBytes(IHDR_LENGTH.toLong() + 4)
        input.readInt()
        return@header input.readInt() == IDAT
      }
    } catch (_: IOException) {
      false
    }
  }

  private const val FIRST_DATA_CHUNK_HEADER_BYTES: Long = 41
  private const val PNG_SIGNATURE: Long = -8552249625308161526L
  private const val IHDR_LENGTH: Int = 13
  private const val IHDR: Int = 0x49484452
  private const val IDAT: Int = 0x49444154
}
