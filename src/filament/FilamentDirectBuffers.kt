package com.phuchienngo.marblemarvelous.filament

import android.content.Context
import android.content.res.AssetFileDescriptor
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.Channels
import java.nio.channels.ReadableByteChannel

internal object FilamentDirectBuffers {
  /**
   * Reads a bundled asset straight into a native (direct) [ByteBuffer].
   *
   * If the asset is stored uncompressed its length is known up-front, so the
   * bytes are streamed into a single pre-sized direct buffer with only a small
   * transient transfer window. Compressed assets (the default — the large KTX
   * textures compress ~4x in the APK) fall back to a heap read then copy.
   */
  fun fromAsset(
    context: Context,
    assetPath: String
  ): ByteBuffer {
    val declaredLength: Int = declaredAssetLength(context, assetPath)
    if (declaredLength >= 0) {
      return context.assets.open(assetPath).use asset@{ inputStream: InputStream ->
        return@asset readDirect(Channels.newChannel(inputStream), declaredLength)
      }
    }
    val bytes: ByteArray =
      context.assets.open(assetPath).use compressedAsset@{ inputStream: InputStream ->
        return@compressedAsset inputStream.readBytes()
      }
    return directBufferOf(bytes)
  }

  fun directBufferOf(bytes: ByteArray): ByteBuffer {
    val buffer: ByteBuffer =
      ByteBuffer
        .allocateDirect(bytes.size)
        .order(ByteOrder.nativeOrder())
    buffer.put(bytes)
    buffer.flip()
    return buffer
  }

  private fun declaredAssetLength(
    context: Context,
    assetPath: String
  ): Int {
    return try {
      context.assets.openFd(assetPath).use assetLength@{ descriptor: AssetFileDescriptor ->
        val length: Long = descriptor.length
        if (length !in 0..Int.MAX_VALUE.toLong()) {
          return@assetLength -1
        }
        return@assetLength length.toInt()
      }
    } catch (_: IOException) {
      // Compressed assets cannot be opened as a file descriptor.
      -1
    }
  }

  fun readDirect(
    channel: ReadableByteChannel,
    length: Int
  ): ByteBuffer {
    val buffer: ByteBuffer =
      ByteBuffer
        .allocateDirect(length)
        .order(ByteOrder.nativeOrder())
    readFully(channel, buffer)
    return buffer
  }

  fun readFully(channel: ReadableByteChannel, buffer: ByteBuffer) {
    val length: Int = buffer.remaining()
    while (buffer.hasRemaining()) {
      if (channel.read(buffer) < 0) {
        throw EOFException("Asset ended before reading $length bytes")
      }
    }
    buffer.flip()
  }
}
