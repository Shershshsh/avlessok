package com.example.log

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object VpnLogger {
    private const val MAX_LOGS = 500
    private val logList = mutableListOf<String>()
    private val _logsFlow = MutableStateFlow<List<String>>(emptyList())
    val logsFlow: StateFlow<List<String>> = _logsFlow.asStateFlow()

    private val timeFormat = SimpleDateFormat("HH:mm:ss.SSS", Locale.getDefault())

    fun log(message: String) {
        val timestamp = timeFormat.format(Date())
        val formattedLine = "[$timestamp] $message"
        synchronized(logList) {
            logList.add(formattedLine)
            if (logList.size > MAX_LOGS) {
                logList.removeAt(0)
            }
            _logsFlow.value = logList.toList()
        }
    }

    fun clear() {
        synchronized(logList) {
            logList.clear()
            _logsFlow.value = emptyList()
        }
    }
}
