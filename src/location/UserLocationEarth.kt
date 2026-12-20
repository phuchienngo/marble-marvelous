package com.phuchienngo.marblemarvelous.location

import android.annotation.SuppressLint
import android.content.Context
import android.content.SharedPreferences
import android.location.Location
import android.location.LocationManager
import android.util.Log
import com.phuchienngo.marblemarvelous.R
import com.phuchienngo.marblemarvelous.permissions.LocationPermissions
import java.io.DataInputStream
import java.util.Locale
import java.util.TimeZone

internal class UserLocationEarth(
  private val context: Context
) {
  private val locationManager: LocationManager =
    context.getSystemService("location") as LocationManager
  private var countryFallback: Pair<String, GeoLocation?>? = null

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
      val locale: Locale =
        context.resources.configuration.locales
          .get(0)
      val country: String = locale.isO3Country
      val cached: Pair<String, GeoLocation?>? = countryFallback
      if (cached?.first == country) {
        return cached.second
      }
      val location: GeoLocation? =
        DataInputStream(context.resources.openRawResource(R.raw.countries).buffered()).use countryData@{ input: DataInputStream ->
          return@countryData readCountryLocation(input, country)
        }
      countryFallback = country to location
      location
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
    internal fun readCountryLocation(
      input: DataInputStream,
      country: String
    ): GeoLocation? {
      if (country.length != 3) {
        return null
      }
      // Each record contains an ASCII ISO 3166-1 alpha-3 code and two big-endian floats.
      val code: Int = (country[0].code shl 16) or (country[1].code shl Byte.SIZE_BITS) or country[2].code
      while (true) {
        val first: Int = input.read()
        if (first < 0) {
          return null
        }
        val record: Int = (first shl 16) or (input.readUnsignedByte() shl Byte.SIZE_BITS) or input.readUnsignedByte()
        if (record == code) {
          val latitude: Float = input.readFloat()
          val longitude: Float = input.readFloat()
          return GeoLocation(longitudeDegrees = longitude, latitudeDegrees = latitude)
        }
        input.skipNBytes(2L * Float.SIZE_BYTES)
      }
    }

    private const val GMT_LONGITUDE: Float = 0.0f
    private const val PREF_LAST_LAT: String = "last_lat"
    private const val PREF_LAST_LNG: String = "last_lng"
    private const val TAG: String = "UserLocationEarth"
  }
}
