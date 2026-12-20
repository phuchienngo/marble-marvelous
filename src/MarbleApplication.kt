package com.phuchienngo.marblemarvelous

import android.app.Application
import com.phuchienngo.marblemarvelous.filament.WallpaperRefreshScheduler
import com.phuchienngo.marblemarvelous.location.UserLocationEarth
import com.phuchienngo.marblemarvelous.space.AuroraActivityProvider
import com.phuchienngo.marblemarvelous.weather.NasaClouds

class MarbleApplication : Application() {
  internal val userLocationEarth: UserLocationEarth by lazy location@{
    return@location UserLocationEarth(this)
  }

  internal val refreshScheduler: WallpaperRefreshScheduler by lazy refresh@{
    return@refresh WallpaperRefreshScheduler(this, NasaClouds(), AuroraActivityProvider())
  }
}
