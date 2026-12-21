package com.phuchienngo.marblemarvelous.filament

import android.content.Context
import android.util.Log
import com.phuchienngo.marblemarvelous.space.AuroraActivityProvider
import com.phuchienngo.marblemarvelous.weather.GoogleClouds
import com.phuchienngo.marblemarvelous.weather.NasaClouds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.isActive
import java.io.File
import kotlin.time.Duration.Companion.minutes

/** One independent poller per feed, shared across all visible engines. */
internal class WallpaperRefreshScheduler(
  private val context: Context,
  private val nasaClouds: NasaClouds,
  private val auroraActivityProvider: AuroraActivityProvider
) {
  private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

  val cloudWeather: StateFlow<CloudWeather?> =
    flow<CloudWeather?> clouds@{
      while (currentCoroutineContext().isActive) {
        val googleCache: File? = GoogleClouds.refresh(context.cacheDir)
        emit(CloudWeather(googleCache, nasaClouds.cloudRevision))
        if (googleCache == null) {
          try {
            nasaClouds.generateCubeFaces(context)
            emit(CloudWeather(null, nasaClouds.cloudRevision))
            nasaClouds.generateCloudProperties(context)
          } catch (cancelled: CancellationException) {
            throw cancelled
          } catch (failure: Exception) {
            Log.e(TAG, "Failed to generate NASA cloud cache", failure)
          }
          emit(CloudWeather(null, nasaClouds.cloudRevision))
        }
        delay(15.minutes)
      }
      return@clouds
    }.stateIn(scope, SharingStarted.WhileSubscribed(), null)

  val auroraActivity: StateFlow<Float?> =
    flow<Float?> aurora@{
      while (currentCoroutineContext().isActive) {
        val activity: Float? = auroraActivityProvider.currentActivity()
        if (activity != null) {
          emit(activity)
        }
        delay(30.minutes)
      }
      return@aurora
    }.stateIn(scope, SharingStarted.WhileSubscribed(), null)

  private companion object {
    const val TAG: String = "WallpaperRefresh"
  }

  data class CloudWeather(val googleCache: File?, val nasaRevision: Int)
}
