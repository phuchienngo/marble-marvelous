package com.phuchienngo.marblemarvelous.filament

import android.os.Handler
import android.os.HandlerThread
import android.service.wallpaper.WallpaperService
import android.util.Log
import android.view.Choreographer
import android.view.Surface
import android.view.SurfaceHolder
import com.phuchienngo.marblemarvelous.location.UserLocationEarth
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.android.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

@AndroidEntryPoint(WallpaperService::class)
open class FilamentWallpaperService : Hilt_FilamentWallpaperService() {
  internal open val style: EarthStyle = EarthStyle.SEASONAL

  @Inject
  internal lateinit var refreshScheduler: WallpaperRefreshScheduler

  @Inject
  internal lateinit var userLocationEarth: UserLocationEarth

  override fun onCreateEngine(): Engine = FilamentWallpaperEngine()

  private inner class FilamentWallpaperEngine :
    Engine(),
    Choreographer.FrameCallback {
    private val renderThread: HandlerThread = HandlerThread(RENDER_THREAD_NAME)
    private val renderHandler: Handler
    private val refreshScope: CoroutineScope
    // Android invalidates the surface on its callback thread before the render thread detaches it.
    @Volatile
    private var surfaceGeneration: Int = 0
    private var attachedGeneration: Int? = null
    private var renderer: FilamentEarthRenderer? = null
    private var frameScheduled = false
    private var frameFailed = false
    private var loadedRevision: Int? = null
    private var isDestroyed = false
    private var isVisible = false
    private val refreshRegistration: WallpaperRefreshRegistration =
      WallpaperRefreshRegistration(
        start = ::startRefresh,
        stop = ::stopRefresh
      )
    private var refreshJob: Job? = null

    init {
      renderThread.start()
      renderHandler = Handler(renderThread.looper)
      refreshScope = CoroutineScope(
        SupervisorJob() + renderHandler.asCoroutineDispatcher(RENDER_THREAD_NAME).immediate
      )
    }

    @Suppress("ktlint:momo-kotlin-convention:require-named-args-on-boolean-literal-calls")
    override fun onCreate(surfaceHolder: SurfaceHolder) {
      super.onCreate(surfaceHolder)
      setTouchEventsEnabled(false)
    }

    override fun onSurfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
      super.onSurfaceChanged(holder, format, width, height)
      val surface: Surface = holder.surface
      val generation: Int = surfaceGeneration
      val preview: Boolean = isPreview
      renderHandler.post changeSurface@{
        updateSurface(surface, generation, width, height, preview)
        return@changeSurface
      }
    }

    override fun onSurfaceRedrawNeeded(holder: SurfaceHolder) {
      super.onSurfaceRedrawNeeded(holder)
      renderHandler.post redrawSurface@{
        renderOnce()
        return@redrawSurface
      }
    }

    override fun onSurfaceDestroyed(holder: SurfaceHolder) {
      surfaceGeneration++
      clearSurfaceFrameRate(holder.surface)
      renderHandler.post destroySurface@{
        attachedGeneration = null
        stopFrameLoop()
        detachSurface()
        return@destroySurface
      }
      super.onSurfaceDestroyed(holder)
    }

    override fun onVisibilityChanged(visible: Boolean) {
      super.onVisibilityChanged(visible)
      renderHandler.post changeVisibility@{
        isVisible = visible
        renderer?.setPaused(!visible)
        if (visible) {
          frameFailed = false
        }
        refreshRegistration.updateVisibility(visible && renderer != null)
        updateFrameLoop()
        return@changeVisibility
      }
    }

    override fun onDestroy() {
      surfaceGeneration++
      renderHandler.post destroyEngine@{
        isDestroyed = true
        stopFrameLoop()
        refreshRegistration.close()
        refreshScope.cancel()
        try {
          renderer?.destroy()
        } catch (throwable: Throwable) {
          Log.e(TAG, "Failed to destroy Filament renderer", throwable)
        } finally {
          renderer = null
          renderThread.quitSafely()
        }
        return@destroyEngine
      }
      super.onDestroy()
    }

    override fun doFrame(frameTimeNanos: Long) {
      frameScheduled = false
      if (!canRender()) {
        return
      }
      if (renderFrame(frameTimeNanos)) {
        updateFrameLoop()
      }
    }

    private fun updateSurface(
      surface: Surface,
      generation: Int,
      width: Int,
      height: Int,
      preview: Boolean
    ) {
      if (isDestroyed || generation != surfaceGeneration || !surface.isValid) {
        return
      }
      frameFailed = false
      val currentRenderer: FilamentEarthRenderer = ensureRenderer(preview) ?: return
      if (generation != surfaceGeneration || !surface.isValid) {
        return
      }
      try {
        currentRenderer.attachSurface(surface)
        currentRenderer.resize(width, height)
        setSurfaceFrameRate(surface, TARGET_FPS.toFloat())
        attachedGeneration = generation
      } catch (throwable: Throwable) {
        Log.e(TAG, "Failed to attach Filament surface", throwable)
        attachedGeneration = null
        stopFrameLoop()
        detachSurface()
        return
      }
      renderOnce()
      updateFrameLoop()
    }

    private fun ensureRenderer(preview: Boolean): FilamentEarthRenderer? {
      val existingRenderer: FilamentEarthRenderer? = renderer
      if (existingRenderer != null) {
        return existingRenderer
      }
      return try {
        val newRenderer: FilamentEarthRenderer =
          FilamentEarthRenderer(
            context = applicationContext,
            isPreview = preview,
            style = style,
            userLocation = userLocationEarth
          )
        newRenderer.setPaused(!isVisible)
        renderer = newRenderer
        refreshRegistration.updateVisibility(isVisible)
        newRenderer
      } catch (throwable: Throwable) {
        Log.e(TAG, "Failed to create Filament renderer", throwable)
        null
      }
    }

    private fun detachSurface() {
      val currentRenderer: FilamentEarthRenderer = renderer ?: return
      try {
        currentRenderer.detachSurface()
      } catch (throwable: Throwable) {
        Log.e(TAG, "Failed to detach surface from Filament renderer", throwable)
      }
    }

    private fun startRefresh() {
      refreshJob = refreshScope.launch observers@{
        if (style == EarthStyle.SEASONAL) {
          launch clouds@{
            return@clouds refreshScheduler.cloudRevision.collect revision@{ revision: Int ->
              if (revision != loadedRevision && reloadCloudMaskAndRender()) {
                loadedRevision = revision
              }
              return@revision
            }
          }
        }
        return@observers refreshScheduler.auroraActivity.collect activity@{ activity: Float? ->
          applyAuroraActivity(activity)
          return@activity
        }
      }
    }

    private fun stopRefresh() {
      refreshJob?.cancel()
      refreshJob = null
    }

    private fun applyAuroraActivity(activity: Float?) {
      if (activity == null || isDestroyed) {
        return
      }
      renderer?.setAuroraActivity(activity)
      renderOnce()
    }

    private suspend fun reloadCloudMaskAndRender(): Boolean {
      val currentRenderer: FilamentEarthRenderer = renderer ?: return false
      return try {
        if (currentRenderer.reloadCloudMask(applicationContext)) {
          renderOnce()
        }
        true
      } catch (cancelled: CancellationException) {
        throw cancelled
      } catch (failure: Exception) {
        Log.e(TAG, "Failed to reload NASA cloud texture", failure)
        false
      }
    }

    private fun renderOnce() {
      if (!canRender()) {
        return
      }
      renderFrame(System.nanoTime())
    }

    private fun renderFrame(frameTimeNanos: Long): Boolean = try {
      renderer?.render(frameTimeNanos)
      true
    } catch (throwable: Throwable) {
      Log.e(TAG, "Filament frame failed", throwable)
      frameFailed = true
      stopFrameLoop()
      false
    }

    private fun updateFrameLoop() {
      if (!canRender()) {
        stopFrameLoop()
        return
      }
      if (frameScheduled) {
        return
      }
      frameScheduled = true
      // First vsync after the delay: keeps the ~18 FPS cadence (few wake-ups)
      // while still presenting aligned to the display refresh.
      Choreographer
        .getInstance()
        .postFrameCallbackDelayed(this, FRAME_INTERVAL_MILLIS)
    }

    private fun stopFrameLoop() {
      if (!frameScheduled) {
        return
      }
      Choreographer
        .getInstance()
        .removeFrameCallback(this)
      frameScheduled = false
    }

    private fun canRender(): Boolean =
      !isDestroyed && !frameFailed && attachedGeneration == surfaceGeneration && isVisible && renderer != null

    private fun setSurfaceFrameRate(surface: Surface, frameRate: Float) {
      if (!surface.isValid) {
        return
      }
      surface.setFrameRate(frameRate, Surface.FRAME_RATE_COMPATIBILITY_FIXED_SOURCE)
    }

    private fun clearSurfaceFrameRate(surface: Surface) {
      if (!surface.isValid) {
        return
      }
      surface.setFrameRate(CLEAR_SURFACE_FRAME_RATE, Surface.FRAME_RATE_COMPATIBILITY_DEFAULT)
    }
  }

  companion object {
    private const val CLEAR_SURFACE_FRAME_RATE: Float = 0.0f
    private const val MILLIS_PER_SECOND: Long = 1000L
    private const val RENDER_THREAD_NAME: String = "MarbleRenderer"
    private const val TAG: String = "FilamentWallpaper"
    private const val TARGET_FPS: Int = 18
    private const val FRAME_INTERVAL_MILLIS: Long = MILLIS_PER_SECOND / TARGET_FPS
  }
}
