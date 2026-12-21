package com.phuchienngo.marblemarvelous.filament

import android.content.Context
import android.util.Log
import com.google.android.filament.Engine
import com.google.android.filament.MaterialInstance
import com.google.android.filament.Texture
import com.google.android.filament.TextureSampler
import com.phuchienngo.marblemarvelous.filament.FilamentRuntime.TextureLease
import com.phuchienngo.marblemarvelous.filament.FilamentUploadBuffers.Upload
import com.phuchienngo.marblemarvelous.weather.GoogleClouds
import com.phuchienngo.marblemarvelous.weather.NasaCloudProperties
import com.phuchienngo.marblemarvelous.weather.NasaCloudPropertyCache
import com.phuchienngo.marblemarvelous.weather.NasaClouds
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.io.FileNotFoundException
import java.nio.ByteBuffer
import java.time.Instant
import java.time.LocalDate
import java.util.Calendar
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.CRC32
import kotlin.coroutines.CoroutineContext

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
    shell: MaterialInstance,
    googleCache: File?
  ): Boolean {
    if (usesAstronomyTextures) {
      return false
    }
    // The renderer can be destroyed while the second weather layer is being read.
    FilamentRuntime.retainEngine(engine)
    try {
      return weatherUploads.withLock uploadWeather@{
        return@uploadWeather replaceWeather(context, engine, surface, shell, googleCache)
      }
    } finally {
      FilamentRuntime.releaseEngine()
    }
  }

  private suspend fun replaceWeather(
    context: Context,
    engine: Engine,
    surface: MaterialInstance,
    shell: MaterialInstance,
    googleCache: File?
  ): Boolean {
    val previous: WeatherTextures? = weather
    val cleanup: FailureCleanupStack = FailureCleanupStack()
    val next: WeatherTextures?
    try {
      next = acquireWeather(context.cacheDir, engine, previous, cleanup, googleCache)
      if (next === previous) {
        return false
      }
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
    if (previous != null && previous.mask !== next?.mask) {
      previous.mask.release()
    }
    if (previous?.properties !== next?.properties) {
      previous?.properties?.release()
    }
    when (next?.signature?.isGoogle) {
      true -> Log.i(TAG, "Bound Google cloud cubemap")
      false -> Log.i(TAG, "Bound NASA cloud coverage")
      else -> Unit
    }
    val propertyFormat: Texture.InternalFormat? = next?.signature?.properties?.layout?.internalFormat
    if (propertyFormat != null) {
      Log.i(TAG, "Bound satellite cloud property texture ($propertyFormat)")
    }
    return true
  }

  private fun bindWeather(materialInstance: MaterialInstance, textures: WeatherTextures?) {
    val properties: Texture? = textures?.properties?.texture
    materialInstance.setParameter(FilamentEarthMaterial.HAS_WEATHER, textures != null)
    materialInstance.setParameter(FilamentEarthMaterial.HAS_GOOGLE_CLOUDS, textures?.signature?.isGoogle == true)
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
    directory: File,
    engine: Engine,
    previous: WeatherTextures?,
    cleanup: FailureCleanupStack,
    googleCache: File?
  ): WeatherTextures? {
    if (googleCache != null && GoogleClouds.isFreshCache(googleCache, Instant.now())) {
      val google: WeatherTextures? = acquireWeatherFiles(
        engine, googleCache, null, CloudTextureLayout.GOOGLE, previous, cleanup
      )
      if (google != null) {
        return google
      }
    }
    val nasa: WeatherTextures? = acquireWeatherFiles(
      engine, NasaClouds.cacheFile(directory), NasaCloudProperties.cacheFile(directory),
      CloudTextureLayout.COVERAGE, previous, cleanup
    )
    if (nasa != null || previous?.signature?.isGoogle == true) {
      return nasa
    }
    return previous
  }

  private suspend fun acquireWeatherFiles(
    engine: Engine,
    coverageFile: File,
    propertiesFile: File?,
    layout: CloudTextureLayout,
    previous: WeatherTextures?,
    cleanup: FailureCleanupStack
  ): WeatherTextures? {
    val version: WeatherCacheVersion? = withContext(Dispatchers.IO) cacheVersion@{
      return@cacheVersion WeatherCacheVersion.read(coverageFile, propertiesFile)
    }
    val shared: ResidentWeather? = residentWeather
    if (version != null && shared != null && version == shared.version) {
      if (previous?.signature == shared.signature) {
        return previous
      }
      val retained: WeatherTextures? = retainWeather(shared.signature, cleanup)
      if (retained != null) {
        Log.i(TAG, "Reused resident cloud textures")
        return retained
      }
    }
    val coverage: CloudLayer = loadCloudLayer(
      engine = engine,
      file = coverageFile,
      expectedDate = null,
      defaultLayout = layout,
      previousTexture = previous?.mask,
      previousSignature = previous?.signature?.coverage,
      cleanup = cleanup,
      compactProperties = false
    ) ?: return null
    val properties: CloudLayer? = if (propertiesFile == null) {
      null
    } else {
      loadCloudLayer(
        engine = engine,
        file = propertiesFile,
        expectedDate = coverage.date,
        defaultLayout = CloudTextureLayout.PROPERTIES,
        previousTexture = previous?.properties,
        previousSignature = previous?.signature?.properties,
        cleanup = cleanup,
        compactProperties = Texture.isTextureSwizzleSupported(engine) &&
          Texture.isTextureFormatSupported(engine, Texture.InternalFormat.RG8)
      )
    }
    val signature: WeatherSignature = WeatherSignature(coverage.signature, properties?.signature)
    if (signature == previous?.signature) {
      return previous
    }
    if (version != null) {
      val latestVersion: WeatherCacheVersion? = withContext(Dispatchers.IO) cacheVersion@{
        return@cacheVersion WeatherCacheVersion.read(coverageFile, propertiesFile)
      }
      if (version == latestVersion) {
        residentWeather = ResidentWeather(version, signature)
      }
    }
    return WeatherTextures(coverage.texture, properties?.texture, signature)
  }

  private fun retainWeather(signature: WeatherSignature, cleanup: FailureCleanupStack): WeatherTextures? {
    val mask: TextureLease = FilamentRuntime.retainTexture(signature.coverage.key) ?: return null
    val propertyKey: String? = signature.properties?.key
    val properties: TextureLease? = if (propertyKey == null) {
      null
    } else {
      FilamentRuntime.retainTexture(propertyKey)
    }
    if (propertyKey != null && properties == null) {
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
    private val weatherUploads: Mutex = Mutex()

    // Only Seasonal replaces its initial cloud texture with satellite observations.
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
      val seasonMask: Int? = FilamentEarthAssetPaths.seasonalPackMask(assetPath)
      if (seasonMask != null && FilamentSeasonalDayMap.isAvailable(context.assets.list(FilamentSeasonalDayMap.DIRECTORY).orEmpty())) {
        return FilamentSeasonalDayMap.open(seasonMask) openPart@{ path: String ->
          return@openPart FilamentXzAssetStream(context.assets, path)
        }.use textureData@{ input: FilamentSeasonalDayMap ->
          return@textureData FilamentKtxCubeTextureArrayLoader.createTexture(engine, input)
        }
      }
      return FilamentXzAssetStream(context.assets, assetPath).use textureData@{ input: FilamentXzAssetStream ->
        return@textureData FilamentKtxCubeTextureArrayLoader.createTexture(engine, input)
      }
    }

    private suspend fun loadCloudLayer(
      engine: Engine,
      file: File,
      expectedDate: LocalDate?,
      defaultLayout: CloudTextureLayout,
      previousTexture: TextureLease?,
      previousSignature: CloudLayerSignature?,
      cleanup: FailureCleanupStack,
      compactProperties: Boolean
    ): CloudLayer? {
      val renderContext: CoroutineContext = currentCoroutineContext().minusKey(Job)
      val checksum: CRC32 = CRC32()
      var source: FileInputStream? = null
      var stagedTexture: Texture? = null
      try {
        val cache: FileInputStream = withContext(Dispatchers.IO) openCache@{
          return@openCache try {
            val snapshot: FileInputStream = file.inputStream()
            source = snapshot
            snapshot
          } catch (_: FileNotFoundException) {
            null
          }
        } ?: return null
        val layout: CloudTextureLayout = if (compactProperties) {
          withContext(Dispatchers.IO) readLayout@{
            val product: NasaCloudProperties.Product? = NasaCloudPropertyCache.readSingleProduct(cache)
            return@readLayout when {
              product == NasaCloudProperties.Product.HEIGHT -> CloudTextureLayout.HEIGHT
              product == NasaCloudProperties.Product.OPTICAL_THICKNESS -> CloudTextureLayout.THICKNESS
              else -> defaultLayout
            }
          }
        } else {
          defaultLayout
        }
        if (previousSignature != null) {
          val digest: CloudCacheDigest = withContext(Dispatchers.IO) readDigest@{
            return@readDigest readCloudCacheDigest(cache, expectedDate, layout)
          } ?: return null
          if (digest.signature == previousSignature) {
            return CloudLayer(digest.date, digest.signature, requireNotNull(previousTexture))
          }
          val resident: TextureLease? = FilamentRuntime.retainTexture(digest.signature.key)
          if (resident != null) {
            cleanup.own(resident, TextureLease::release)
            return CloudLayer(digest.date, digest.signature, resident)
          }
        }
        return FilamentUploadBuffers.Batch().use layer@{ tailBuffers: FilamentUploadBuffers.Batch ->
          val decoded: DecodedCloudLayer = withContext(Dispatchers.IO) readLayer@{
            val date: LocalDate = NasaClouds.readCacheFaces(cache, layout.faceBytes, expectedDate, layout.product) readFace@{
                face: Int, reader: NasaClouds.CacheFaceReader ->
              Upload(layout.faceBytes).use uploadBase@{ base: Upload ->
                reader.readFace(base.bytes)
                base.bytes.flip()
                checksum.update(base.bytes)
                base.bytes.rewind()
                withContext(renderContext) uploadFace@{
                  val texture: Texture = stagedTexture ?: createCloudTexture(engine, layout)
                  stagedTexture = texture
                  uploadCloudFace(engine, texture, layout, face, base)
                  return@uploadFace
                }
                return@uploadBase
              }
              return@readFace
            } ?: return@readLayer null
            val mips: List<Upload> = readCloudMipTail(cache, date, layout, tailBuffers) ?: return@readLayer null
            return@readLayer DecodedCloudLayer(date, mips)
          } ?: return@layer null

          val signature: CloudLayerSignature = CloudLayerSignature(layout, checksum.value)
          var pending: CloudUpload? = null
          val lease: TextureLease = FilamentRuntime.acquireTexture(signature.key) acquireCloud@{
            val texture: Texture = requireNotNull(stagedTexture)
            pending = uploadCloudTail(engine, texture, layout, decoded.mips)
            stagedTexture = null
            return@acquireCloud texture
          }
          cleanup.own(lease, TextureLease::release)
          pending?.await()
          return@layer CloudLayer(decoded.date, signature, lease)
        }
      } finally {
        try {
          val unusedTexture: Texture? = stagedTexture
          if (unusedTexture != null) {
            engine.destroyTexture(unusedTexture)
            engine.flush()
          }
        } finally {
          source?.close()
        }
      }
    }

    private fun readCloudCacheDigest(
      cache: FileInputStream,
      expectedDate: LocalDate?,
      layout: CloudTextureLayout
    ): CloudCacheDigest? {
      return Upload(layout.cacheGroupBytes).use scanCloudCache@{ scratch: Upload ->
        val checksum: CRC32 = CRC32()
        val date: LocalDate = NasaClouds.readCacheFaces(cache, layout.faceBytes, expectedDate, layout.product) digestFace@{
            _: Int, reader: NasaClouds.CacheFaceReader ->
          repeat(layout.faceBytes / layout.cacheGroupBytes) digestRows@{
            scratch.bytes.clear()
            reader.readBlocks(scratch.bytes)
            scratch.bytes.flip()
            checksum.update(scratch.bytes)
            return@digestRows
          }
          return@digestFace
        } ?: return@scanCloudCache null
        return@scanCloudCache CloudCacheDigest(date, CloudLayerSignature(layout, checksum.value))
      }
    }

    // A second pass keeps the six-face mip tail separate from the full-face base uploads.
    private suspend fun readCloudMipTail(
      cache: FileInputStream,
      date: LocalDate,
      layout: CloudTextureLayout,
      uploads: FilamentUploadBuffers.Batch
    ): List<Upload>? {
      val tailFaceSize: Int = layout.faceSize shr STREAMED_MIP_COUNT
      val tail: Upload = uploads.allocate(NasaClouds.FACE_COUNT * tailFaceSize * tailFaceSize * layout.channels)
      val rows: Int = layout.cacheGroupBytes / (layout.faceSize * layout.channels)
      val scope: CoroutineContext = currentCoroutineContext()
      Upload(layout.cacheGroupBytes).use readTail@{ scratch: Upload ->
        NasaClouds.readCacheFaces(cache, layout.faceBytes, date, layout.product) readFace@{ _: Int, reader: NasaClouds.CacheFaceReader ->
          repeat(layout.faceBytes / layout.cacheGroupBytes) downsampleRows@{
            scope.ensureActive()
            scratch.bytes.clear()
            reader.readBlocks(scratch.bytes)
            scratch.bytes.flip()
            downsampleCloudRows(scratch.bytes, tail.bytes, layout.faceSize, rows, layout.channels, sourceOffset = 0)
            return@downsampleRows
          }
          return@readFace
        } ?: return null
        return@readTail
      }
      tail.bytes.flip()
      return createCloudMipBuffers(tail, tailFaceSize, layout.channels, uploads)
    }

    private fun createCloudTexture(engine: Engine, layout: CloudTextureLayout): Texture {
      val builder: Texture.Builder = Texture
        .Builder()
        .sampler(CLOUD_MASK_TEXTURE_TARGET)
        .usage(Texture.Usage.UPLOADABLE or Texture.Usage.SAMPLEABLE)
        .format(layout.internalFormat)
        .width(layout.faceSize)
        .height(layout.faceSize)
        .levels(mipLevelCount(layout.faceSize))
      // Expose the absent value and validity as zeros, in the same channels as the full RGBA texture.
      when (layout) {
        CloudTextureLayout.HEIGHT -> builder.swizzle(
          Texture.Swizzle.CHANNEL_0, Texture.Swizzle.CHANNEL_1,
          Texture.Swizzle.SUBSTITUTE_ZERO, Texture.Swizzle.SUBSTITUTE_ZERO
        )
        CloudTextureLayout.THICKNESS -> builder.swizzle(
          Texture.Swizzle.SUBSTITUTE_ZERO, Texture.Swizzle.SUBSTITUTE_ZERO,
          Texture.Swizzle.CHANNEL_0, Texture.Swizzle.CHANNEL_1
        )
        CloudTextureLayout.GOOGLE, CloudTextureLayout.COVERAGE, CloudTextureLayout.PROPERTIES -> Unit
      }
      return builder.build(engine)
    }

    private suspend fun uploadCloudFace(
      engine: Engine,
      texture: Texture,
      layout: CloudTextureLayout,
      face: Int,
      base: Upload
    ) {
      val pending: CloudUpload = CloudUpload(1)
      base.submit(pending::releaseMip) uploadBase@{ buffer: ByteBuffer, release: Runnable ->
        val descriptor: Texture.PixelBufferDescriptor = cloudDescriptor(layout, buffer, release)
        texture.setImage(engine, 0, 0, 0, face, layout.faceSize, layout.faceSize, 1, descriptor)
        return@uploadBase
      }
      engine.flush()
      pending.await()
    }

    private fun uploadCloudTail(
      engine: Engine,
      texture: Texture,
      layout: CloudTextureLayout,
      mipBuffers: List<Upload>
    ): CloudUpload {
      val pending: CloudUpload = CloudUpload(mipBuffers.size)
      for (index: Int in mipBuffers.indices) {
        mipBuffers[index].submit(pending::releaseMip) setImage@{ buffer: ByteBuffer, release: Runnable ->
          setCubemapImage(texture, engine, index + STREAMED_MIP_COUNT, layout, buffer, release)
          return@setImage
        }
      }
      engine.flush()
      return pending
    }

    internal fun mipLevelCount(faceSize: Int): Int {
      require(faceSize > 0)
      return Int.SIZE_BITS - Integer.numberOfLeadingZeros(faceSize)
    }

    private fun createCloudMipBuffers(
      firstLevel: Upload,
      firstFaceSize: Int,
      channels: Int,
      uploads: FilamentUploadBuffers.Batch
    ): List<Upload> {
      val mipBuffers: MutableList<Upload> = ArrayList(mipLevelCount(firstFaceSize))
      mipBuffers.add(firstLevel)
      var sourceBuffer: ByteBuffer = firstLevel.bytes
      var sourceFaceSize: Int = firstFaceSize
      while (sourceFaceSize > 1) {
        val faceSize: Int = sourceFaceSize / 2
        val nextBuffer: Upload = uploads.allocate(NasaClouds.FACE_COUNT * faceSize * faceSize * channels)
        downsampleCloudFaces(sourceBuffer, nextBuffer.bytes, sourceFaceSize, channels)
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
      val sourceFaceBytes: Int = sourceFaceSize * sourceFaceSize * channels
      for (faceIndex: Int in 0 until NasaClouds.FACE_COUNT) {
        downsampleCloudRows(sourceBuffer, targetBuffer, sourceFaceSize, sourceFaceSize, channels, faceIndex * sourceFaceBytes)
      }
      targetBuffer.flip()
    }

    internal fun downsampleCloudRows(
      sourceBuffer: ByteBuffer,
      targetBuffer: ByteBuffer,
      sourceWidth: Int,
      sourceRows: Int,
      channels: Int,
      sourceOffset: Int
    ) {
      val rowBytes: Int = sourceWidth * channels
      val samplesPerRow: Int = rowBytes / 2
      for (targetY: Int in 0 until sourceRows / 2) {
        val sourceRowOffset: Int = sourceOffset + targetY * 2 * rowBytes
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

    private fun cloudDescriptor(
      layout: CloudTextureLayout,
      uploadBuffer: ByteBuffer,
      release: Runnable
    ): Texture.PixelBufferDescriptor {
      val descriptor: Texture.PixelBufferDescriptor = Texture.PixelBufferDescriptor(
        uploadBuffer,
        layout.format,
        Texture.Type.UBYTE,
        1
      )
      descriptor.setCallback(FilamentUploadBuffers.releaseExecutor, release)
      return descriptor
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
      val descriptor: Texture.PixelBufferDescriptor = cloudDescriptor(layout, uploadBuffer, release)
      val size: Int = layout.faceSize shr level
      val faceBytes: Int = size * size * layout.channels
      val faceOffsets: IntArray =
        IntArray(NasaClouds.FACE_COUNT) { faceIndex: Int ->
          return@IntArray faceIndex * faceBytes
        }
      texture.setImage(engine, level, descriptor, faceOffsets)
    }

    private class DecodedCloudLayer(
      val date: LocalDate,
      val mips: List<Upload>
    )

    private class CloudLayer(val date: LocalDate, val signature: CloudLayerSignature, val texture: TextureLease)

    private class CloudCacheDigest(val date: LocalDate, val signature: CloudLayerSignature)

    private class CloudUpload(mipCount: Int) {
      private val pending: AtomicInteger = AtomicInteger(mipCount)
      private val completion: CompletableDeferred<Unit> = CompletableDeferred()

      suspend fun await() = completion.await()

      fun releaseMip() {
        if (pending.decrementAndGet() == 0) {
          FilamentRuntime.renderHandler.post notifyRender@{
            completion.complete(Unit)
            return@notifyRender
          }
        }
      }
    }

    private data class CloudLayerSignature(val layout: CloudTextureLayout, val checksum: Long) {
      val key: String
        get() = "weather/${layout.name}/$checksum"
    }

    private data class WeatherSignature(val coverage: CloudLayerSignature, val properties: CloudLayerSignature?) {
      val isGoogle: Boolean
        get() = coverage.layout == CloudTextureLayout.GOOGLE
    }

    private data class ResidentWeather(val version: WeatherCacheVersion, val signature: WeatherSignature)

    private enum class CloudTextureLayout(
      val faceSize: Int,
      val channels: Int,
      val internalFormat: Texture.InternalFormat,
      val format: Texture.Format,
      val product: NasaCloudProperties.Product?
    ) {
      GOOGLE(GoogleClouds.FACE_SIZE, 1, Texture.InternalFormat.R8, Texture.Format.R, null),
      COVERAGE(NasaClouds.FACE, 1, Texture.InternalFormat.R8, Texture.Format.R, null),
      PROPERTIES(
        NasaCloudProperties.FACE_SIZE, NasaCloudProperties.CHANNELS,
        Texture.InternalFormat.RGBA8, Texture.Format.RGBA, null
      ),
      HEIGHT(
        NasaCloudProperties.FACE_SIZE, NasaCloudProperties.MEASUREMENT_CHANNELS, Texture.InternalFormat.RG8, Texture.Format.RG,
        NasaCloudProperties.Product.HEIGHT
      ),
      THICKNESS(
        NasaCloudProperties.FACE_SIZE, NasaCloudProperties.MEASUREMENT_CHANNELS, Texture.InternalFormat.RG8, Texture.Format.RG,
        NasaCloudProperties.Product.OPTICAL_THICKNESS
      );

      val faceBytes: Int = faceSize * faceSize * channels
      val cacheGroupBytes: Int = if (product == null) {
        CACHE_GROUP_BYTES
      } else {
        NasaCloudProperties.PLANE_BYTES * channels
      }
    }

    internal val CLOUD_MASK_TEXTURE_TARGET: Texture.Sampler = Texture.Sampler.SAMPLER_CUBEMAP
    // Whole cache groups keep the packed property reader aligned with each row upload.
    private const val CACHE_GROUP_BYTES: Int = NasaCloudProperties.DECODED_GROUP_BYTES
    // Filament 1.72's Android per-face upload miscalculates the size of a nonzero mip.
    private const val STREAMED_MIP_COUNT: Int = 1
    private const val MIP_AVERAGE_ROUNDING: Int = 2
    private const val MIP_SAMPLE_COUNT: Int = 4
    private const val UNSIGNED_BYTE_MASK: Int = 0xFF
  }
}
