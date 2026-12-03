package com.example.data

import android.graphics.drawable.Drawable

data class InstalledApp(
    val packageName: String,
    val name: String,
    val icon: Drawable? = null,
    val isSystemApp: Boolean = false,
    val currentAction: String? = null // "PROXY", "DIRECT", "BLOCK", or null
)
