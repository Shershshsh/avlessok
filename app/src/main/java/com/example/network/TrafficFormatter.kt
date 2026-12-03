package com.example.network

import java.util.Locale

object TrafficFormatter {

    fun formatBytes(bytes: Long): String {
        val safe = bytes.coerceAtLeast(0L)
        return when {
            safe < 1024L -> "$safe Б"
            safe < 1024L * 1024L -> String.format(Locale.US, "%.1f КБ", safe / 1024.0)
            safe < 1024L * 1024L * 1024L -> String.format(Locale.US, "%.1f МБ", safe / (1024.0 * 1024.0))
            else -> String.format(Locale.US, "%.2f ГБ", safe / (1024.0 * 1024.0 * 1024.0))
        }
    }

    fun formatSpeed(bytesPerSec: Long): String {
        val safe = bytesPerSec.coerceAtLeast(0L)
        return when {
            safe < 1024L -> "$safe Б/с"
            safe < 1024L * 1024L -> String.format(Locale.US, "%.1f КБ/с", safe / 1024.0)
            else -> String.format(Locale.US, "%.2f МБ/с", safe / (1024.0 * 1024.0))
        }
    }

    fun formatDuration(elapsedMs: Long): String {
        val totalSeconds = (elapsedMs / 1000L).coerceAtLeast(0L)
        val hours = totalSeconds / 3600L
        val minutes = (totalSeconds % 3600L) / 60L
        val seconds = totalSeconds % 60L
        return if (hours > 0) {
            String.format(Locale.US, "%02d:%02d:%02d", hours, minutes, seconds)
        } else {
            String.format(Locale.US, "%02d:%02d", minutes, seconds)
        }
    }
}
