package com.signalfinder.app

import android.content.Context
import android.content.SharedPreferences

/** Small on-device settings store (the chosen voice). */
object Ann {
    fun prefs(c: Context): SharedPreferences = c.applicationContext.getSharedPreferences("rw_ann", Context.MODE_PRIVATE)
}
