package com.phuchienngo.marblemarvelous.filament

import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.NoSuchFileException
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.attribute.FileTime

/** Identifies the files behind a set of GPU textures after an atomic cache replacement. */
@ConsistentCopyVisibility
internal data class WeatherCacheVersion private constructor(
  private val coverage: FileStamp,
  private val properties: FileStamp?
) {
  private data class FileStamp(val key: Any, val length: Long, val modified: FileTime)

  companion object {
    fun read(coverage: File, properties: File?): WeatherCacheVersion? {
      return try {
        val mask: FileStamp = stamp(coverage)
        val physical: FileStamp? = try {
          if (properties == null) {
            null
          } else {
            stamp(properties)
          }
        } catch (_: NoSuchFileException) {
          null
        }
        WeatherCacheVersion(mask, physical)
      } catch (_: IOException) {
        null
      }
    }

    private fun stamp(file: File): FileStamp {
      val attrs: BasicFileAttributes = Files.readAttributes(file.toPath(), BasicFileAttributes::class.java)
      val key: Any = attrs.fileKey() ?: throw IOException("Missing cache file identity")
      return FileStamp(key, attrs.size(), attrs.lastModifiedTime())
    }
  }
}
