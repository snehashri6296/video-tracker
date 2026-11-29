package com.sneha.videotracker

import android.app.Application
import com.sneha.videotracker.data.Prefs
import com.sneha.videotracker.data.Repository
import com.sneha.videotracker.data.TrackerDb

class VideoTrackerApp : Application() {
    val repository by lazy { Repository(TrackerDb.create(this).dao()) }
    val prefs by lazy { Prefs(this) }
}
