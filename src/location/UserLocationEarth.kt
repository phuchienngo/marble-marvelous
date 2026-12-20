package com.phuchienngo.marblemarvelous.location

import android.annotation.SuppressLint
import android.content.Context
import android.content.SharedPreferences
import android.location.Location
import android.location.LocationManager
import android.util.Log
import com.phuchienngo.marblemarvelous.R
import com.phuchienngo.marblemarvelous.permissions.LocationPermissions
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.BufferedReader
import java.util.Locale
import java.util.TimeZone
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class UserLocationEarth
@Inject
constructor(
  @param:ApplicationContext private val context: Context
) {
  private val locationManager: LocationManager =
    context.getSystemService("location") as LocationManager
  private var countriesJson: String? = null

  @SuppressLint("MissingPermission")
  @Suppress("ktlint:momo-kotlin-convention:no-scope-functions") // SharedPreferences.Editor.apply is an Android API.
  @Synchronized
  fun lastKnown(): GeoLocation {
    if (!LocationPermissions.isGranted(context)) {
      return getFallbackLocation()
    }
    val preferences: SharedPreferences = getSharedPreferences()
    val location: Location? =
      try {
        locationManager.getLastKnownLocation(LocationManager.PASSIVE_PROVIDER)
      } catch (_: SecurityException) {
        // While-in-use access can be unavailable when only a wallpaper is visible.
        null
      }
    if (location != null) {
      val lat: Float = location.latitude.toFloat()
      val lng: Float = location.longitude.toFloat()
      preferences
        .edit()
        .putFloat(PREF_LAST_LNG, lng)
        .putFloat(PREF_LAST_LAT, lat)
        .apply()
      return GeoLocation(
        longitudeDegrees = lng,
        latitudeDegrees = lat
      )
    }
    return getCachedLocation(preferences) ?: getFallbackLocation()
  }

  private fun getCachedLocation(preferences: SharedPreferences): GeoLocation? {
    if (!preferences.contains(PREF_LAST_LNG) || !preferences.contains(PREF_LAST_LAT)) {
      return null
    }
    return GeoLocation(
      longitudeDegrees = preferences.getFloat(PREF_LAST_LNG, 0.0f),
      latitudeDegrees = preferences.getFloat(PREF_LAST_LAT, 0.0f)
    )
  }

  private fun getFallbackLocation(): GeoLocation {
    val timeZoneLocation: GeoLocation =
      LocationFallback.fromTimeZone(TimeZone.getDefault(), System.currentTimeMillis())
    if (timeZoneLocation.longitudeDegrees != GMT_LONGITUDE) {
      return timeZoneLocation
    }
    return getCountryFallbackLocation() ?: timeZoneLocation
  }

  private fun getCountryFallbackLocation(): GeoLocation? {
    return try {
      if (countriesJson == null) {
        countriesJson =
          context.resources
            .openRawResource(R.raw.countries)
            .bufferedReader()
            .use countryData@{ reader: BufferedReader ->
              return@countryData reader.readText()
            }
      }
      val locale: Locale =
        context.resources.configuration.locales
          .get(0)
      val country: String = locale.isO3Country
      parseCountryLocation(requireNotNull(countriesJson), country)
    } catch (e: Exception) {
      Log.e(TAG, "Cannot load country fallback location", e)
      null
    }
  }

  private fun getSharedPreferences(): SharedPreferences =
    context
      .createDeviceProtectedStorageContext()
      .getSharedPreferences("location", 0)

  companion object {
    internal fun parseCountryLocation(
      json: String,
      country: String
    ): GeoLocation? {
      val countryPattern: Regex =
        Regex(
          "\\\"${Regex.escape(country)}\\\"\\s*:\\s*\\[\\s*\\\"(?:\\\\.|[^\\\"])*\\\"\\s*," +
            "\\s*(-?\\d+(?:\\.\\d+)?)\\s*,\\s*(-?\\d+(?:\\.\\d+)?)"
        )
      val match: MatchResult = countryPattern.find(json) ?: return null
      val latitude: Float = match.groupValues[1].toFloatOrNull() ?: return null
      val longitude: Float = match.groupValues[2].toFloatOrNull() ?: return null
      return GeoLocation(longitudeDegrees = longitude, latitudeDegrees = latitude)
    }

    private const val GMT_LONGITUDE: Float = 0.0f
    private const val PREF_LAST_LAT: String = "last_lat"
    private const val PREF_LAST_LNG: String = "last_lng"
    private const val TAG: String = "UserLocationEarth"
  }
}
