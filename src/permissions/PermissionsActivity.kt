package com.phuchienngo.marblemarvelous.permissions

import android.app.Activity
import android.graphics.Color
import android.os.Bundle
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.phuchienngo.marblemarvelous.R
import com.phuchienngo.marblemarvelous.location.UserLocationEarth
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent

class PermissionsActivity : Activity() {
  private lateinit var location: Button

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    val padding: Int = (24 * resources.displayMetrics.density).toInt()
    val content: LinearLayout = LinearLayout(this)
    content.orientation = LinearLayout.VERTICAL
    content.setPadding(padding, padding, padding, padding)
    content.setBackgroundColor(Color.rgb(13, 24, 41))
    val title: TextView = TextView(this)
    title.setText(R.string.permissions_activity)
    title.setTextColor(Color.WHITE)
    title.textSize = 22f
    content.addView(title)

    val description: TextView = TextView(this)
    description.setTextColor(Color.LTGRAY)
    description.setPadding(0, padding, 0, padding)
    description.setText(R.string.location_explanation)
    content.addView(description)
    location = Button(this)
    location.setOnClickListener request@{ _: View ->
      if (!LocationPermissions.isGranted(this)) {
        requestPermissions(LocationPermissions.requested(), PERMISSION_REQUEST_CODE)
      }
      return@request
    }
    content.addView(location)
    val done: Button = Button(this)
    done.setText(R.string.done)
    done.setOnClickListener close@{ _: View ->
      finish()
      return@close
    }
    content.addView(done)
    val scroll: ScrollView = ScrollView(this)
    scroll.addView(content)
    setContentView(scroll)
  }

  override fun onResume() {
    super.onResume()
    updateLocation(LocationPermissions.isGranted(this))
  }

  override fun onRequestPermissionsResult(
    requestCode: Int,
    permissions: Array<out String>,
    grantResults: IntArray
  ) {
    super.onRequestPermissionsResult(requestCode, permissions, grantResults)
    if (requestCode == PERMISSION_REQUEST_CODE) {
      updateLocation(LocationPermissions.isGranted(permissions, grantResults))
    }
  }

  private fun updateLocation(granted: Boolean) {
    location.isEnabled = !granted
    if (granted) {
      // Capture an available fix while the settings activity has foreground access.
      EntryPointAccessors
        .fromApplication(this, LocationEntryPoint::class.java)
        .userLocationEarth()
        .lastKnown()
      location.setText(R.string.location_enabled)
    } else {
      location.setText(R.string.permission_location)
    }
  }

  private companion object {
    const val PERMISSION_REQUEST_CODE: Int = 1
  }

  @EntryPoint
  @InstallIn(SingletonComponent::class)
  interface LocationEntryPoint {
    fun userLocationEarth(): UserLocationEarth
  }
}
