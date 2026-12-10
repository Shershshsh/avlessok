package com.example.log

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.time.LocalTime
import java.time.format.DateTimeFormatter

/**
 * Thread-safe in-memory ring buffer logger exposed as a [StateFlow] for the Dashboard log terminal.
 */
object VpnLogger {
    private const val MAX_LOGS = 500
    private val logList = ArrayDeque<String>(MAX_LOGS)
    private val _logsFlow = MutableStateFlow<List<String>>(emptyList())
    val logsFlow: StateFlow<List<String>> = _logsFlow.asStateFlow()

    private val timeFormatter: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm:ss.SSS")

    fun log(message: String) {
        val timestamp = LocalTime.now().format(timeFormatter)
        val formattedLine = "[$timestamp] $message"
        synchronized(logList) {
            if (logList.size >= MAX_LOGS) {
                logList.removeFirst()
            }
            logList.addLast(formattedLine)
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
