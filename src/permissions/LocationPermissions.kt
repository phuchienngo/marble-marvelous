package com.phuchienngo.marblemarvelous.permissions

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager

internal object LocationPermissions {
  private const val COARSE: String = Manifest.permission.ACCESS_COARSE_LOCATION
  private const val FINE: String = Manifest.permission.ACCESS_FINE_LOCATION

  fun requested(): Array<String> = arrayOf(COARSE, FINE)

  fun isGranted(context: Context): Boolean =
    context.checkSelfPermission(COARSE) == PackageManager.PERMISSION_GRANTED ||
      context.checkSelfPermission(FINE) == PackageManager.PERMISSION_GRANTED

  fun isGranted(permissions: Array<out String>, results: IntArray): Boolean {
    for (index in permissions.indices) {
      val name: String = permissions[index]
      if ((name == COARSE || name == FINE) &&
        results.getOrNull(index) == PackageManager.PERMISSION_GRANTED
      ) {
        return true
      }
    }
    return false
  }
}
