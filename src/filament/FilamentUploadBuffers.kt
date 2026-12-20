package com.phuchienngo.marblemarvelous.filament

import android.os.SharedMemory
import android.system.ErrnoException
import java.nio.ByteBuffer
import java.nio.channels.ReadableByteChannel

internal object FilamentUploadBuffers {
  /**
   * Attaching a callback to a [com.google.android.filament.Texture.PixelBufferDescriptor]
   * makes Filament retain the backing [java.nio.ByteBuffer] (via a JNI global
   * reference) until the asynchronous GPU upload finishes, at which point it
   * invokes this callback and drops the reference so the buffer can be
   * reclaimed. No extra bookkeeping is required on our side, so the callback
   * itself is a no-op.
   */
  val RELEASE_AFTER_UPLOAD: Runnable = Runnable release@{
    return@release
  }

  fun readAndUpload(
    channel: ReadableByteChannel,
    length: Int,
    upload: (ByteBuffer, Runnable) -> Unit
  ) {
    val mapping: ByteBuffer? = if (length >= MAPPED_UPLOAD_MIN_BYTES) {
      map(length)
    } else {
      null
    }
    val buffer: ByteBuffer = mapping ?: ByteBuffer.allocateDirect(length)
    val release: Runnable = if (mapping == null) {
      RELEASE_AFTER_UPLOAD
    } else {
      Runnable unmap@{
        SharedMemory.unmap(mapping)
        return@unmap
      }
    }
    try {
      FilamentDirectBuffers.readFully(channel, buffer)
      upload(buffer, release)
    } catch (failure: Throwable) {
      if (mapping != null) {
        SharedMemory.unmap(mapping)
      }
      throw failure
    }
  }

  // Mapped upload pages can leave the process as soon as Filament releases them.
  // On Android, allocateDirect uses memory managed by the runtime's GC.
  private fun map(length: Int): ByteBuffer? {
    return try {
      SharedMemory.create("Marble texture upload", length).use mapping@{ memory: SharedMemory ->
        return@mapping memory.mapReadWrite()
      }
    } catch (_: ErrnoException) {
      null
    }
  }

  private const val MAPPED_UPLOAD_MIN_BYTES: Int = 256 * 1024
}
