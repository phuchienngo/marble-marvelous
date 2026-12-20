package com.phuchienngo.marblemarvelous.filament

import android.content.Context
import android.util.Log
import com.google.android.filament.Engine
import com.google.android.filament.MaterialInstance
import com.google.android.filament.Texture
import com.google.android.filament.TextureSampler
import com.phuchienngo.marblemarvelous.filament.FilamentRuntime.TextureLease
import com.phuchienngo.marblemarvelous.filament.FilamentUploadBuffers.Upload
import com.phuchienngo.marblemarvelous.weather.NasaCloudProperties
import com.phuchienngo.marblemarvelous.weather.NasaClouds
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.tukaani.xz.XZInputStream
import java.io.File
import java.io.InputStream
import java.nio.ByteBuffer
import java.time.LocalDate
import java.util.Calendar
import java.util.zip.CRC32

internal class FilamentEarthTextures private constructor(
  private val usesAstronomyTextures: Boolean,
  private val dayMap: TextureLease,
  private val nightMap: TextureLease,
  private val cloudDetailMap: TextureLease
) {
  private val sampler: TextureSampler = createSampler()
  private var weather: WeatherTextures? = null
  val hasWeather: Boolean
    get() = weather != null

  fun bind(materialInstance: MaterialInstance) {
    materialInstance.setParameter(FilamentEarthMaterial.ASTRONOMY, usesAstronomyTextures)
    materialInstance.setParameter(FilamentEarthMaterial.DAY_MAP, dayMap.texture, sampler)
    materialInstance.setParameter(FilamentEarthMaterial.NIGHT_MAP, nightMap.texture, sampler)
    bindWeather(materialInstance, weather)
  }

  fun bindCloudShell(materialInstance: MaterialInstance) {
    materialInstance.setParameter(FilamentEarthMaterial.CLOUD_DETAIL_MAP, cloudDetailMap.texture, sampler)
    bindWeather(materialInstance, weather)
  }

  fun destroy() {
    weather?.mask?.release()
    weather?.properties?.release()
    dayMap.release()
    nightMap.release()
    cloudDetailMap.release()
  }

  suspend fun reloadCloudMask(
    context: Context,
    engine: Engine,
    surface: MaterialInstance,
    shell: MaterialInstance
  ): Boolean {
    if (usesAstronomyTextures) {
      return false
    }
    val previous: WeatherTextures? = weather
    val cleanup: FailureCleanupStack = FailureCleanupStack()
    val next: WeatherTextures
    try {
      next = acquireWeather(context, engine, previous, cleanup) ?: return false
      cleanup.register restoreSurface@{
        bindWeather(surface, previous)
        return@restoreSurface
      }
      bindWeather(surface, next)
      cleanup.register restoreShell@{
        bindWeather(shell, previous)
        return@restoreShell
      }
      bindWeather(shell, next)
      cleanup.dismiss()
    } catch (failure: Throwable) {
      cleanup.cleanUpFailure(failure)
      throw failure
    }

    weather = next
    if (previous != null && previous.mask !== next.mask) {
      previous.mask.release()
    }
    if (previous?.properties !== next.properties) {
      previous?.properties?.release()
    }
    if (next.properties != null) {
      Log.i(TAG, "Bound satellite cloud height and optical thickness texture")
    }
    return true
  }

  private fun bindWeather(materialInstance: MaterialInstance, textures: WeatherTextures?) {
    val properties: Texture? = textures?.properties?.texture
    materialInstance.setParameter(FilamentEarthMaterial.HAS_WEATHER, textures != null)
    materialInstance.setParameter(
      FilamentEarthMaterial.CLOUD_MASK_MAP,
      textures?.mask?.texture ?: cloudDetailMap.texture,
      sampler
    )
    materialInstance.setParameter(FilamentEarthMaterial.HAS_CLOUD_PROPERTIES, properties != null)
    materialInstance.setParameter(FilamentEarthMaterial.CLOUD_PROPERTIES_MAP, properties ?: cloudDetailMap.texture, sampler)
  }

  private class WeatherTextures(
    val mask: TextureLease,
    val properties: TextureLease?,
    val signature: WeatherSignature
  )

  private suspend fun acquireWeather(
    context: Context,
    engine: Engine,
    previous: WeatherTextures?,
    cleanup: FailureCleanupStack
  ): WeatherTextures? {
    val version: WeatherCacheVersion? = withContext(Dispatchers.IO) cacheVersion@{
      return@cacheVersion readCacheVersion(context.cacheDir)
    }
    val shared: ResidentWeather? = residentWeather
    if (version != null && shared != null && version == shared.version) {
      if (previous?.signature == shared.signature) {
        return null
      }
      val retained: WeatherTextures? = retainWeather(shared.signature, cleanup)
      if (retained != null) {
        Log.i(TAG, "Reused resident NASA cloud textures")
        return retained
      }
    }
    val uploads: FilamentUploadBuffers.Batch = FilamentUploadBuffers.Batch()
    try {
      val cached: CachedFaces = readCloudFacesBuffer(context, previous?.signature, version, uploads) ?: return null
      val mask: TextureLease = if (cached.maskMipBuffers != null) {
        acquireCloudTexture(engine, cached.maskMipBuffers, CloudTextureLayout.COVERAGE, cached.signature.coverage, cleanup)
      } else {
        requireNotNull(previous).mask
      }
      val propertyChecksum: Long? = cached.signature.properties
      val properties: TextureLease? = when {
        propertyChecksum == null -> null
        cached.propertyMipBuffers == null -> requireNotNull(previous).properties
        else -> {
          acquireCloudTexture(engine, cached.propertyMipBuffers, CloudTextureLayout.PROPERTIES, propertyChecksum, cleanup)
        }
      }
      if (cached.version != null) {
        residentWeather = ResidentWeather(cached.version, cached.signature)
      }
      return WeatherTextures(mask, properties, cached.signature)
    } finally {
      uploads.close()
    }
  }

  private fun retainWeather(signature: WeatherSignature, cleanup: FailureCleanupStack): WeatherTextures? {
    val mask: TextureLease = FilamentRuntime.retainTexture(
      CloudTextureLayout.COVERAGE.key(signature.coverage)
    ) ?: return null
    val checksum: Long? = signature.properties
    val properties: TextureLease? = if (checksum == null) {
      null
    } else {
      FilamentRuntime.retainTexture(CloudTextureLayout.PROPERTIES.key(checksum))
    }
    if (checksum != null && properties == null) {
      mask.release()
      return null
    }
    cleanup.own(mask, TextureLease::release)
    if (properties != null) {
      cleanup.own(properties, TextureLease::release)
    }
    return WeatherTextures(mask, properties, signature)
  }

  companion object {
    private const val TAG: String = "FilamentEarthTextures"
    internal val SURFACE_MIN_FILTER: TextureSampler.MinFilter =
      TextureSampler.MinFilter.LINEAR_MIPMAP_LINEAR
    internal const val SURFACE_ANISOTROPY: Float = 4.0f
    // Metadata only. GPU resources still belong to live renderer leases.
    private var residentWeather: ResidentWeather? = null

    // Only Seasonal replaces its initial cloud texture with the NASA cache.
    fun create(context: Context, engine: Engine, style: EarthStyle): FilamentEarthTextures {
      val calendar: Calendar = Calendar.getInstance()
      val month: Int = calendar.get(Calendar.MONTH) + 1
      val cleanup: FailureCleanupStack = FailureCleanupStack()
      val astronomyFiles: Set<String> = context.assets
        .list("astronomy")
        .orEmpty()
        .toSet()
      val usesAstronomyTextures: Boolean = style.usesAstronomyTextures && hasAstronomySet(astronomyFiles)
      fun load(path: String): TextureLease {
        val lease: TextureLease = FilamentRuntime.acquireTexture(path) loadAsset@{
          return@loadAsset loadKtxTexture(context, engine, path)
        }
        return cleanup.own(lease, TextureLease::release)
      }
      try {
        val dayMap: TextureLease = load(
          if (usesAstronomyTextures) {
            "astronomy/day.ktx.xz"
          } else {
            FilamentEarthAssetPaths.dayMapForMonth(month)
          }
        )
        val nightMap: TextureLease = load(
          if (usesAstronomyTextures) {
            "astronomy/night.ktx.xz"
          } else {
            FilamentEarthAssetPaths.NIGHT_MAP
          }
        )
        // Use the detailed texture in all wallpapers, even before MODIS arrives.
        val cloudDetailMap: TextureLease = load(cloudDetailAsset(astronomyFiles))
        val textures: FilamentEarthTextures = FilamentEarthTextures(
          usesAstronomyTextures = usesAstronomyTextures,
          dayMap = dayMap,
          nightMap = nightMap,
          cloudDetailMap = cloudDetailMap
        )
        cleanup.dismiss()
        return textures
      } catch (failure: Throwable) {
        cleanup.cleanUpFailure(failure)
        throw failure
      }
    }

    internal fun hasAstronomySet(files: Set<String>): Boolean =
      files.containsAll(setOf("day.ktx.xz", "night.ktx.xz", "clouds.ktx.xz"))

    internal fun cloudDetailAsset(astronomyFiles: Set<String>): String =
      if ("clouds.ktx.xz" in astronomyFiles) {
        "astronomy/clouds.ktx.xz"
      } else {
        FilamentEarthAssetPaths.CLOUD_DETAIL_MAP
      }

    private fun createSampler(): TextureSampler {
      val sampler: TextureSampler =
        TextureSampler(
          SURFACE_MIN_FILTER,
          TextureSampler.MagFilter.LINEAR,
          TextureSampler.WrapMode.CLAMP_TO_EDGE
        )
      sampler.setAnisotropy(SURFACE_ANISOTROPY)
      return sampler
    }

    private fun loadKtxTexture(
      context: Context,
      engine: Engine,
      assetPath: String
    ): Texture {
      return context.assets.open(assetPath).use packedTexture@{ asset: InputStream ->
        return@packedTexture XZInputStream(asset, XZ_MEMORY_LIMIT_KIB).use textureData@{ input: XZInputStream ->
          return@textureData FilamentKtxCubeTextureArrayLoader.createTexture(engine, input)
        }
      }
    }

    /**
     * Reads the six cached faces, computes their content checksum, and builds
     * the complete direct-buffer mip chain, or returns null if any face is
     * missing. All CPU and file work runs in one IO context.
     */
    private suspend fun readCloudFacesBuffer(
      context: Context,
      previousSignature: WeatherSignature?,
      version: WeatherCacheVersion?,
      uploads: FilamentUploadBuffers.Batch
    ): CachedFaces? {
      return withContext(Dispatchers.IO) readWeather@{
        val directory: File = context.cacheDir
        val coverageFile: File = NasaClouds.cacheFile(directory)
        if (!coverageFile.isFile) {
          return@readWeather null
        }
        val coverage: Upload = uploads.allocate(NasaClouds.CACHE_FACE_BYTES)
        val date: LocalDate = NasaClouds.readCache(coverageFile, coverage.bytes, expectedDate = null)
          ?: return@readWeather null
        coverage.bytes.flip()

        val properties: Upload? = readProperties(directory, date, uploads)
        val propertiesChecksum: Long? = if (properties == null) {
          null
        } else {
          checksumOf(properties.bytes)
        }
        val signature: WeatherSignature = WeatherSignature(checksumOf(coverage.bytes), propertiesChecksum)
        if (signature == previousSignature) {
          return@readWeather null
        }
        return@readWeather CachedFaces(
          maskMipBuffers = if (signature.coverage == previousSignature?.coverage) {
            null
          } else {
            createCloudMipBuffers(coverage, CloudTextureLayout.COVERAGE, uploads)
          },
          propertyMipBuffers = if (properties == null || signature.properties == previousSignature?.properties) {
            null
          } else {
            createCloudMipBuffers(properties, CloudTextureLayout.PROPERTIES, uploads)
          },
          signature = signature,
          version = if (version != null && version == readCacheVersion(directory)) {
            version
          } else {
            null
          }
        )
      }
    }

    private fun readCacheVersion(directory: File): WeatherCacheVersion? =
      WeatherCacheVersion.read(NasaClouds.cacheFile(directory), NasaCloudProperties.cacheFile(directory))

    private fun readProperties(directory: File, date: LocalDate, uploads: FilamentUploadBuffers.Batch): Upload? {
      val file: File = NasaCloudProperties.cacheFile(directory)
      if (!file.isFile) {
        return null
      }
      val buffer: Upload = uploads.allocate(NasaCloudProperties.FACE_BYTES)
      if (NasaClouds.readCache(file, buffer.bytes, expectedDate = date) == null) {
        return null
      }
      buffer.bytes.flip()
      return buffer
    }

    private fun acquireCloudTexture(
      engine: Engine,
      mipBuffers: List<Upload>,
      layout: CloudTextureLayout,
      checksum: Long,
      cleanup: FailureCleanupStack
    ): TextureLease {
      val lease: TextureLease = FilamentRuntime.acquireTexture(layout.key(checksum)) uploadCloud@{
        return@uploadCloud uploadCloudTexture(engine, mipBuffers, layout)
      }
      return cleanup.own(lease, TextureLease::release)
    }

    private fun uploadCloudTexture(
      engine: Engine,
      mipBuffers: List<Upload>,
      layout: CloudTextureLayout
    ): Texture {
      val texture: Texture = Texture
        .Builder()
        .sampler(CLOUD_MASK_TEXTURE_TARGET)
        .usage(Texture.Usage.UPLOADABLE or Texture.Usage.SAMPLEABLE)
        .format(layout.internalFormat)
        .width(layout.faceSize)
        .height(layout.faceSize)
        .levels(mipBuffers.size)
        .build(engine)
      val cleanup: FailureCleanupStack = FailureCleanupStack()
      cleanup.own(texture, engine::destroyTexture)
      try {
        for (level: Int in mipBuffers.indices) {
          mipBuffers[level].submit setImage@{ buffer: ByteBuffer, release: Runnable ->
            setCubemapImage(texture, engine, level, layout, buffer, release)
            return@setImage
          }
        }
        cleanup.dismiss()
        return texture
      } catch (failure: Throwable) {
        cleanup.cleanUpFailure(failure)
        throw failure
      }
    }

    internal fun mipLevelCount(faceSize: Int): Int {
      require(faceSize > 0)
      return Int.SIZE_BITS - Integer.numberOfLeadingZeros(faceSize)
    }

    /** CRC over the buffer's remaining bytes; restores its position afterwards. */
    private fun checksumOf(buffer: ByteBuffer): Long {
      val checksum: CRC32 = CRC32()
      buffer.mark()
      checksum.update(buffer)
      buffer.reset()
      return checksum.value
    }

    private fun createCloudMipBuffers(
      baseLevelBuffer: Upload,
      layout: CloudTextureLayout,
      uploads: FilamentUploadBuffers.Batch
    ): List<Upload> {
      val mipBuffers: MutableList<Upload> = ArrayList(mipLevelCount(layout.faceSize))
      mipBuffers.add(baseLevelBuffer)
      var sourceBuffer: ByteBuffer = baseLevelBuffer.bytes
      var sourceFaceSize: Int = layout.faceSize
      while (sourceFaceSize > 1) {
        val faceSize: Int = sourceFaceSize / 2
        val nextBuffer: Upload = uploads.allocate(NasaClouds.FACE_COUNT * faceSize * faceSize * layout.channels)
        downsampleCloudFaces(sourceBuffer, nextBuffer.bytes, sourceFaceSize, layout.channels)
        mipBuffers.add(nextBuffer)
        sourceBuffer = nextBuffer.bytes
        sourceFaceSize = faceSize
      }
      return mipBuffers
    }

    internal fun downsampleCloudFaces(
      sourceBuffer: ByteBuffer,
      targetBuffer: ByteBuffer,
      sourceFaceSize: Int,
      channels: Int
    ) {
      val targetFaceSize: Int = sourceFaceSize / 2
      val rowBytes: Int = sourceFaceSize * channels
      val sourceFaceBytes: Int = rowBytes * sourceFaceSize
      val samplesPerRow: Int = targetFaceSize * channels
      for (faceIndex: Int in 0 until NasaClouds.FACE_COUNT) {
        val faceOffset: Int = faceIndex * sourceFaceBytes
        for (targetY: Int in 0 until targetFaceSize) {
          val sourceRowOffset: Int = faceOffset + targetY * 2 * rowBytes
          for (sample: Int in 0 until samplesPerRow) {
            // Double the pixel coordinate and keep the channel within that pixel.
            val offset: Int = sourceRowOffset + 2 * sample - sample % channels
            val sum: Int =
              (sourceBuffer.get(offset).toInt() and UNSIGNED_BYTE_MASK) +
                (sourceBuffer.get(offset + channels).toInt() and UNSIGNED_BYTE_MASK) +
                (sourceBuffer.get(offset + rowBytes).toInt() and UNSIGNED_BYTE_MASK) +
                (sourceBuffer.get(offset + rowBytes + channels).toInt() and UNSIGNED_BYTE_MASK)
            targetBuffer.put(((sum + MIP_AVERAGE_ROUNDING) / MIP_SAMPLE_COUNT).toByte())
          }
        }
      }
      targetBuffer.flip()
    }

    @Suppress("DEPRECATION")
    private fun setCubemapImage(
      texture: Texture,
      engine: Engine,
      level: Int,
      layout: CloudTextureLayout,
      uploadBuffer: ByteBuffer,
      release: Runnable
    ) {
      val descriptor: Texture.PixelBufferDescriptor =
        Texture.PixelBufferDescriptor(
          uploadBuffer,
          layout.format,
          Texture.Type.UBYTE,
          1
        )
      descriptor.setCallback(FilamentRuntime.renderHandler, release)
      val size: Int = layout.faceSize shr level
      val faceBytes: Int = size * size * layout.channels
      val faceOffsets: IntArray =
        IntArray(NasaClouds.FACE_COUNT) { faceIndex: Int ->
          return@IntArray faceIndex * faceBytes
        }
      texture.setImage(engine, level, descriptor, faceOffsets)
    }

    private class CachedFaces(
      val maskMipBuffers: List<Upload>?,
      val propertyMipBuffers: List<Upload>?,
      val signature: WeatherSignature,
      val version: WeatherCacheVersion?
    )

    private data class WeatherSignature(val coverage: Long, val properties: Long?)

    private data class ResidentWeather(val version: WeatherCacheVersion, val signature: WeatherSignature)

    private enum class CloudTextureLayout(
      val faceSize: Int,
      val channels: Int,
      val internalFormat: Texture.InternalFormat,
      val format: Texture.Format
    ) {
      COVERAGE(NasaClouds.FACE, 1, Texture.InternalFormat.R8, Texture.Format.R),
      PROPERTIES(NasaCloudProperties.FACE_SIZE, NasaCloudProperties.CHANNELS, Texture.InternalFormat.RGBA8, Texture.Format.RGBA);

      fun key(checksum: Long): String = "nasa/$name/$checksum"
    }

    internal val CLOUD_MASK_TEXTURE_TARGET: Texture.Sampler = Texture.Sampler.SAMPLER_CUBEMAP
    private const val MIP_AVERAGE_ROUNDING: Int = 2
    private const val MIP_SAMPLE_COUNT: Int = 4
    private const val UNSIGNED_BYTE_MASK: Int = 0xFF
    private const val XZ_MEMORY_LIMIT_KIB: Int = 2048
  }
}
