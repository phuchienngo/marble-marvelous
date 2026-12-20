package com.phuchienngo.marblemarvelous.filament

import android.content.Context
import android.util.Log
import com.phuchienngo.marblemarvelous.space.AuroraActivityProvider
import com.phuchienngo.marblemarvelous.weather.NasaClouds
import dagger.hilt.android.qualifiers.ApplicationContext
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
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes

/** One independent poller per feed, shared across all visible engines. */
@Singleton
internal class WallpaperRefreshScheduler
@Inject
constructor(
  @param:ApplicationContext private val context: Context,
  private val nasaClouds: NasaClouds,
  private val auroraActivityProvider: AuroraActivityProvider
) {
  private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

  val cloudRevision: StateFlow<Int> =
    flow clouds@{
      while (currentCoroutineContext().isActive) {
        // A cancelled previous collection may have committed while we were hidden.
        emit(nasaClouds.cloudRevision)
        try {
          nasaClouds.generateCubeFaces(context)
          emit(nasaClouds.cloudRevision)
          nasaClouds.generateCloudProperties(context)
        } catch (cancelled: CancellationException) {
          throw cancelled
        } catch (failure: Exception) {
          Log.e(TAG, "Failed to generate NASA cloud cache", failure)
        }
        emit(nasaClouds.cloudRevision)
        delay(1.hours)
      }
      return@clouds
    }.stateIn(scope, SharingStarted.WhileSubscribed(), nasaClouds.cloudRevision)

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
}
