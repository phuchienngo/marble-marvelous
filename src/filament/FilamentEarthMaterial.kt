package com.phuchienngo.marblemarvelous.filament

import android.content.Context
import com.google.android.filament.Engine
import com.google.android.filament.Material

internal object FilamentEarthMaterial {
  fun create(
    context: Context,
    engine: Engine
  ): Material = FilamentMaterialLoader.load(context, engine, ASSET_PATH)

  fun createCloudShell(
    context: Context,
    engine: Engine
  ): Material = FilamentMaterialLoader.load(context, engine, CLOUD_SHELL_ASSET_PATH)

  const val ASTRONOMY: String = "astronomy"
  const val HAS_WEATHER: String = "hasWeather"
  const val HAS_CLOUD_PROPERTIES: String = "hasCloudProperties"
  const val CLOUD_PROPERTIES_MAP: String = "cloudPropertiesMap"
  const val ASSET_PATH: String = "filament/earth.filamat"
  const val CLOUD_SHELL_ASSET_PATH: String = "filament/cloud-shell.filamat"
  const val CLOUD_DETAIL_MAP: String = "cloudDetailMap"
  const val CLOUD_MASK_MAP: String = "cloudMaskMap"
  const val DAY_MAP: String = "dayMap"
  const val NIGHT_MAP: String = "nightMap"
  const val SUN_DIRECTION: String = "sunDirection"
  const val USER_LOCATION: String = "userLocation"
  const val TIME: String = "time"
  const val AURORA_ACTIVITY: String = "auroraActivity"
}
