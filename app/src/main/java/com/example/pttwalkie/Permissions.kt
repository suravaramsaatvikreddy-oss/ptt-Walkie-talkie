package com.example.pttwalkie

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat

/**
 * Runtime permissions needed for the current Android version.
 *
 *  - API 24-30 : RECORD_AUDIO + location (fine & coarse). Location *services* must also be ON.
 *  - API 31-32 : RECORD_AUDIO + BLUETOOTH_SCAN/ADVERTISE/CONNECT + location (Wi-Fi scanning).
 *  - API 33+   : RECORD_AUDIO + BLUETOOTH_SCAN/ADVERTISE/CONNECT + NEARBY_WIFI_DEVICES.
 */
fun requiredPermissions(): Array<String> {
    val list = mutableListOf(Manifest.permission.RECORD_AUDIO)

    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        list += Manifest.permission.BLUETOOTH_SCAN
        list += Manifest.permission.BLUETOOTH_ADVERTISE
        list += Manifest.permission.BLUETOOTH_CONNECT
    }
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        list += Manifest.permission.NEARBY_WIFI_DEVICES
    }
    if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.S_V2) {
        // Android 12+ requires FINE and COARSE to be requested together.
        list += Manifest.permission.ACCESS_FINE_LOCATION
        list += Manifest.permission.ACCESS_COARSE_LOCATION
    }
    return list.toTypedArray()
}

fun Context.hasAllPermissions(): Boolean = requiredPermissions().all {
    ContextCompat.checkSelfPermission(this, it) == PackageManager.PERMISSION_GRANTED
}
