package com.phuchienngo.marblemarvelous.filament

import android.os.SharedMemory
import android.system.ErrnoException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.Executor

internal object FilamentUploadBuffers {
  // Once Filament releases an upload, unmap it immediately even during a batch of texture loads.
  val releaseExecutor: Executor = Executor(Runnable::run)
  private val RELEASE_AFTER_UPLOAD: Runnable = Runnable release@{
    return@release
  }

  fun fillAndUpload(
    length: Int,
    fill: (ByteBuffer) -> Unit,
    upload: (ByteBuffer, Runnable) -> Unit
  ) {
    Upload(length).use staging@{ staging: Upload ->
      fill(staging.bytes)
      staging.submit(onReleased = null, upload = upload)
      return@staging
    }
  }

  class Batch : AutoCloseable {
    private val uploads: MutableList<Upload> = mutableListOf()

    fun allocate(length: Int): Upload {
      val upload: Upload = Upload(length)
      uploads.add(upload)
      return upload
    }

    override fun close() {
      for (upload: Upload in uploads) {
        upload.close()
      }
      uploads.clear()
    }
  }

  class Upload(length: Int) : AutoCloseable {
    private var ownedMapping: ByteBuffer? = if (length >= MAPPED_UPLOAD_MIN_BYTES) {
      map(length)
    } else {
      null
    }
    val bytes: ByteBuffer = (ownedMapping ?: ByteBuffer.allocateDirect(length)).order(ByteOrder.nativeOrder())

    // The caller sets this release callback on Filament's upload descriptor.
    // Only uploads accepted by Filament transfer ownership of mapped pages.
    fun submit(onReleased: (() -> Unit)?, upload: (ByteBuffer, Runnable) -> Unit) {
      val mapping: ByteBuffer? = ownedMapping
      val release: Runnable = if (mapping == null && onReleased == null) {
        RELEASE_AFTER_UPLOAD
      } else {
        Runnable releaseUpload@{
          if (mapping != null) {
            SharedMemory.unmap(mapping)
          }
          onReleased?.invoke()
          return@releaseUpload
        }
      }
      upload(bytes, release)
      ownedMapping = null
    }

    override fun close() {
      val mapping: ByteBuffer = ownedMapping ?: return
      ownedMapping = null
      SharedMemory.unmap(mapping)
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

  // Cubemap faces are now uploaded separately. Map the medium mip faces as well.
  private const val MAPPED_UPLOAD_MIN_BYTES: Int = 16 * 1024
}
