package com.phuchienngo.marblemarvelous.filament

import android.content.res.AssetManager
import java.io.IOException
import java.io.InputStream
import java.util.Objects

/** Streams an XZ-compressed asset through the native decoder. */
internal class FilamentXzAssetStream(assets: AssetManager, path: String) : InputStream() {
  private val singleByte: ByteArray = ByteArray(1)
  private var handle: Long = openNative(assets, path)

  override fun read(): Int {
    if (read(singleByte, 0, 1) < 0) {
      return -1
    }
    return singleByte[0].toInt() and 0xFF
  }

  override fun read(bytes: ByteArray, offset: Int, count: Int): Int {
    Objects.checkFromIndexSize(offset, count, bytes.size)
    if (handle == 0L) {
      throw IOException("XZ asset stream is closed")
    }
    if (count == 0) {
      return 0
    }
    return readNative(handle, bytes, offset, count)
  }

  override fun close() {
    val previous: Long = handle
    handle = 0L
    if (previous != 0L) {
      closeNative(previous)
    }
  }

  private external fun openNative(assets: AssetManager, path: String): Long
  private external fun readNative(handle: Long, bytes: ByteArray, offset: Int, count: Int): Int
  private external fun closeNative(handle: Long)

  private companion object {
    init {
      System.loadLibrary("marble_xz")
    }
  }
}
