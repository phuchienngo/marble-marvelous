package com.phuchienngo.marblemarvelous.filament

import android.content.res.AssetManager
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ReadOnlyBufferException
import java.nio.channels.ClosedChannelException
import java.nio.channels.ReadableByteChannel
import java.util.Objects

/** Streams an XZ-compressed asset through the native decoder. */
internal class FilamentXzAssetStream(assets: AssetManager, path: String) : InputStream(), ReadableByteChannel {
  private val singleByte: ByteArray = ByteArray(1)
  @Volatile
  private var handle: Long = openNative(assets, path)

  @Synchronized
  override fun read(): Int {
    if (read(singleByte, 0, 1) < 0) {
      return -1
    }
    return singleByte[0].toInt() and 0xFF
  }

  @Synchronized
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

  @Synchronized
  override fun read(dst: ByteBuffer): Int {
    if (!isOpen) {
      throw ClosedChannelException()
    }
    if (dst.isReadOnly) {
      throw ReadOnlyBufferException()
    }
    val count: Int = dst.remaining()
    if (count == 0) {
      return 0
    }
    val offset: Int = dst.position()
    val bytesRead: Int = if (dst.isDirect) {
      readDirectNative(handle, dst, offset, count)
    } else {
      readNative(handle, dst.array(), dst.arrayOffset() + offset, count)
    }
    if (bytesRead > 0) {
      dst.position(offset + bytesRead)
    }
    return bytesRead
  }

  override fun isOpen(): Boolean = handle != 0L

  @Synchronized
  override fun close() {
    val previous: Long = handle
    handle = 0L
    if (previous != 0L) {
      closeNative(previous)
    }
  }

  private external fun openNative(assets: AssetManager, path: String): Long
  private external fun readNative(handle: Long, bytes: ByteArray, offset: Int, count: Int): Int
  private external fun readDirectNative(handle: Long, buffer: ByteBuffer, offset: Int, count: Int): Int
  private external fun closeNative(handle: Long)

  private companion object {
    init {
      System.loadLibrary("marble_xz")
    }
  }
}
