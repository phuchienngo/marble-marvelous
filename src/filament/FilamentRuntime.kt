package com.phuchienngo.marblemarvelous.filament

import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.util.Log
import com.google.android.filament.ColorGrading
import com.google.android.filament.Engine
import com.google.android.filament.Filament
import com.google.android.filament.Texture

internal object FilamentRuntime {
  val renderHandler: Handler by lazy(::createRenderHandler)
  private var initialized: Boolean = false
  private var engine: Engine? = null
  private var engineUsers: Int = 0
  private var sceneAssets: FilamentSceneAssets? = null
  private val sharedTextures: MutableMap<String, TextureEntry> = mutableMapOf()

  fun acquireEngine(): Engine {
    check(Looper.myLooper() === renderHandler.looper)
    val existing: Engine? = engine
    if (existing != null) {
      engineUsers++
      return existing
    }
    if (!initialized) {
      Filament.init()
      initialized = true
    }
    val created: Engine = createEngine()
    engine = created
    engineUsers = 1
    return created
  }

  private fun createEngine(): Engine {
    // This Galaxy S25 variant has lower graphics memory use with OpenGL.
    if (Build.MODEL == "SM-S931B" && Build.SOC_MODEL == "SM8750") {
      try {
        return buildEngine(Engine.Backend.OPENGL)
      } catch (failure: IllegalStateException) {
        Log.w(TAG, "OpenGL engine creation failed, trying Vulkan", failure)
      }
    }
    return buildEngine(Engine.Backend.VULKAN)
  }

  private fun buildEngine(backend: Engine.Backend): Engine {
    val config: Engine.Config = Engine.Config()
    // The wallpaper submits a globe, cloud shell and starfield on a single render thread.
    config.jobSystemThreadCount = 1
    // The views render directly to their surfaces with post-processing disabled.
    val colorGrading: ColorGrading.Builder = ColorGrading.Builder().quality(ColorGrading.QualityLevel.LOW)
    return Engine.Builder().backend(backend).config(config).colorGrading(colorGrading).build()
  }

  fun retainEngine(current: Engine) {
    check(Looper.myLooper() === renderHandler.looper && engine === current && engineUsers > 0)
    engineUsers++
  }

  fun releaseEngine() {
    check(Looper.myLooper() === renderHandler.looper && engineUsers > 0)
    val current: Engine = requireNotNull(engine)
    engineUsers--
    if (engineUsers == 0) {
      engine = null
      sharedTextures.clear()
      val assets: FilamentSceneAssets? = sceneAssets
      sceneAssets = null
      try {
        assets?.destroy(current)
      } finally {
        current.destroy()
      }
      return
    }
    current.flush()
  }

  fun sceneAssets(context: Context): FilamentSceneAssets {
    check(Looper.myLooper() === renderHandler.looper && engineUsers > 0)
    val existing: FilamentSceneAssets? = sceneAssets
    if (existing != null) {
      return existing
    }
    val created: FilamentSceneAssets = FilamentSceneAssets.create(context, requireNotNull(engine))
    sceneAssets = created
    return created
  }

  fun acquireTexture(key: String, load: () -> Texture): TextureLease {
    val retained: TextureLease? = retainTexture(key)
    if (retained != null) {
      return retained
    }
    val texture: Texture = load()
    sharedTextures[key] = TextureEntry(texture)
    return TextureLease(texture, key)
  }

  fun retainTexture(key: String): TextureLease? {
    check(Looper.myLooper() === renderHandler.looper && engineUsers > 0)
    val existing: TextureEntry = sharedTextures[key] ?: return null
    existing.references++
    return TextureLease(existing.texture, key)
  }

  private fun releaseTexture(key: String) {
    check(Looper.myLooper() === renderHandler.looper)
    val entry: TextureEntry = requireNotNull(sharedTextures[key])
    entry.references--
    if (entry.references == 0) {
      sharedTextures.remove(key)
      requireNotNull(engine).destroyTexture(entry.texture)
    }
  }

  private fun createRenderHandler(): Handler {
    val thread: HandlerThread = HandlerThread(RENDER_THREAD_NAME)
    thread.start()
    return Handler(thread.looper)
  }

  private const val RENDER_THREAD_NAME: String = "MarbleRenderer"
  private const val TAG: String = "FilamentRuntime"

  class TextureLease internal constructor(val texture: Texture, private val key: String) {
    fun release() = releaseTexture(key)
  }

  private class TextureEntry(val texture: Texture) {
    var references: Int = 1
  }
}
