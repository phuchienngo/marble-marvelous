package com.phuchienngo.marblemarvelous.filament

import android.os.Handler
import android.service.wallpaper.WallpaperService
import android.util.Log
import android.view.Choreographer
import android.view.Surface
import android.view.SurfaceHolder
import com.phuchienngo.marblemarvelous.MarbleApplication
import com.phuchienngo.marblemarvelous.filament.WallpaperRefreshScheduler.CloudWeather
import com.phuchienngo.marblemarvelous.location.UserLocationEarth
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.android.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

open class FilamentWallpaperService : WallpaperService() {
  internal open val style: EarthStyle = EarthStyle.SEASONAL

  override fun onCreateEngine(): Engine {
    val app: MarbleApplication = application as MarbleApplication
    return FilamentWallpaperEngine(app.refreshScheduler, app.userLocationEarth)
  }

  private inner class FilamentWallpaperEngine(
    private val refreshScheduler: WallpaperRefreshScheduler,
    private val userLocationEarth: UserLocationEarth
  ) :
    Engine(),
    Choreographer.FrameCallback {
    private val renderHandler: Handler = FilamentRuntime.renderHandler
    private val refreshScope: CoroutineScope = CoroutineScope(
      SupervisorJob() + renderHandler.asCoroutineDispatcher().immediate
    )
    // Android invalidates the surface on its callback thread before the render thread detaches it.
    @Volatile
    private var surfaceGeneration: Int = 0
    private var attachedSurface: WallpaperSurface? = null
    private var lastSurface: WallpaperSurface? = null
    private val motionClock: FilamentEarthMotionClock = FilamentEarthMotionClock()
    private var renderer: FilamentEarthRenderer? = null
    private var frameScheduled = false
    private var frameFailed = false
    private var loadedWeather: CloudWeather? = null
    private var waitForCachedWeather: Boolean = false
    private var isDestroyed = false
    private var isVisible = false
    private val releaseHiddenSurface: Runnable = Runnable releaseSurface@{
      if (!isVisible) {
        attachedSurface = null
        detachSurface()
      }
      return@releaseSurface
    }
    private val releaseHiddenRenderer: Runnable = Runnable releaseHidden@{
      if (!isVisible) {
        waitForCachedWeather = waitForCachedWeather || renderer?.hasWeather() == true
        destroyRenderer()
      }
      return@releaseHidden
    }
    private val refreshRegistration: WallpaperRefreshRegistration =
      WallpaperRefreshRegistration(
        start = ::startRefresh,
        stop = ::stopRefresh
      )
    private var refreshJob: Job? = null

    @Suppress("ktlint:momo-kotlin-convention:require-named-args-on-boolean-literal-calls")
    override fun onCreate(surfaceHolder: SurfaceHolder) {
      super.onCreate(surfaceHolder)
      setTouchEventsEnabled(false)
    }

    override fun onSurfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
      super.onSurfaceChanged(holder, format, width, height)
      val surface: WallpaperSurface = WallpaperSurface(holder.surface, surfaceGeneration, width, height, isPreview)
      renderHandler.post changeSurface@{
        lastSurface = surface
        updateSurface(surface)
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
        lastSurface = null
        attachedSurface = null
        renderHandler.removeCallbacks(releaseHiddenSurface)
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
          renderHandler.removeCallbacks(releaseHiddenSurface)
          renderHandler.removeCallbacks(releaseHiddenRenderer)
          frameFailed = false
          val surface: WallpaperSurface? = lastSurface
          if (surface != null && attachedSurface !== surface) {
            updateSurface(surface)
          }
        } else {
          scheduleHiddenRelease()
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
        lastSurface = null
        stopFrameLoop()
        renderHandler.removeCallbacks(releaseHiddenSurface)
        renderHandler.removeCallbacks(releaseHiddenRenderer)
        refreshRegistration.close()
        refreshScope.cancel()
        destroyRenderer()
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

    private fun updateSurface(state: WallpaperSurface) {
      val surface: Surface = state.surface
      if (isDestroyed || !isVisible || state.generation != surfaceGeneration || !surface.isValid) {
        return
      }
      frameFailed = false
      val currentRenderer: FilamentEarthRenderer = ensureRenderer(state.preview) ?: return
      if (state.generation != surfaceGeneration || !surface.isValid) {
        return
      }
      try {
        currentRenderer.attachSurface(surface)
        currentRenderer.resize(state.width, state.height)
        setSurfaceFrameRate(surface, TARGET_FPS.toFloat())
        attachedSurface = state
      } catch (throwable: Throwable) {
        Log.e(TAG, "Failed to attach Filament surface", throwable)
        attachedSurface = null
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
            userLocation = userLocationEarth,
            motionClock = motionClock
          )
        newRenderer.setPaused(paused = false)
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
            return@clouds refreshScheduler.cloudWeather.collect updateWeather@{ update: CloudWeather? ->
              if (update != null && update != loadedWeather && reloadCloudMaskAndRender(update)) {
                loadedWeather = update
              }
              return@updateWeather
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

    private suspend fun reloadCloudMaskAndRender(update: CloudWeather): Boolean {
      val currentRenderer: FilamentEarthRenderer = renderer ?: return false
      return try {
        val changed: Boolean = currentRenderer.reloadCloudMask(applicationContext, update.googleCache)
        renderWeatherFrame(changed)
        true
      } catch (cancelled: CancellationException) {
        throw cancelled
      } catch (failure: Exception) {
        Log.e(TAG, "Failed to reload cloud texture", failure)
        renderWeatherFrame(changed = false)
        false
      }
    }

    private fun renderWeatherFrame(changed: Boolean) {
      val wasWaiting: Boolean = waitForCachedWeather
      waitForCachedWeather = false
      if (changed || wasWaiting) {
        renderOnce()
      }
      if (wasWaiting) {
        updateFrameLoop()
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
      !isDestroyed && !frameFailed && !waitForCachedWeather &&
        attachedSurface?.generation == surfaceGeneration && isVisible && renderer != null

    private fun scheduleHiddenRelease() {
      if (isVisible || renderer == null) {
        return
      }
      if (attachedSurface != null && !renderHandler.hasCallbacks(releaseHiddenSurface)) {
        renderHandler.postDelayed(releaseHiddenSurface, HIDDEN_SURFACE_DELAY_MILLIS)
      }
      if (!renderHandler.hasCallbacks(releaseHiddenRenderer)) {
        renderHandler.postDelayed(releaseHiddenRenderer, HIDDEN_RENDERER_DELAY_MILLIS)
      }
    }

    private fun destroyRenderer() {
      val currentRenderer: FilamentEarthRenderer = renderer ?: return
      renderer = null
      attachedSurface = null
      loadedWeather = null
      try {
        currentRenderer.destroy()
      } catch (throwable: Throwable) {
        Log.e(TAG, "Failed to destroy Filament renderer", throwable)
      }
    }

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

  private data class WallpaperSurface(
    val surface: Surface,
    val generation: Int,
    val width: Int,
    val height: Int,
    val preview: Boolean
  )

  companion object {
    private const val CLEAR_SURFACE_FRAME_RATE: Float = 0.0f
    private const val HIDDEN_SURFACE_DELAY_MILLIS: Long = 200L
    private const val HIDDEN_RENDERER_DELAY_MILLIS: Long = 8_000L
    private const val MILLIS_PER_SECOND: Long = 1000L
    private const val TAG: String = "FilamentWallpaper"
    private const val TARGET_FPS: Int = 18
    private const val FRAME_INTERVAL_MILLIS: Long = MILLIS_PER_SECOND / TARGET_FPS
  }
}
