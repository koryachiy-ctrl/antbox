package com.antbox.sandbox.logs

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

enum class LogCategory(val label: String) {
    NETWORK("Сеть / DNS"),
    APP("Приложения"),
    BLOCKED("Блокировка"),
    SYSTEM("Среда")
}

data class AntLogEntry(
    val id: Long,
    val timestamp: String,
    val category: LogCategory,
    val actor: String,
    val message: String,
    val isSuspicious: Boolean = false
)

object AntLogStore {
    private const val MAX_LOGS = 500
    private var nextId = 1L
    private val timeFormat = SimpleDateFormat("HH:mm:ss", Locale.getDefault())

    private val _logs = MutableStateFlow<List<AntLogEntry>>(emptyList())
    val logs: StateFlow<List<AntLogEntry>> = _logs.asStateFlow()

    private val _isPaused = MutableStateFlow(false)
    val isPaused: StateFlow<Boolean> = _isPaused.asStateFlow()

    @Synchronized
    fun add(
        category: LogCategory,
        actor: String,
        message: String,
        isSuspicious: Boolean = false
    ) {
        if (_isPaused.value) return
        val entry = AntLogEntry(
            id = nextId++,
            timestamp = timeFormat.format(Date()),
            category = category,
            actor = actor,
            message = message,
            isSuspicious = isSuspicious
        )
        val updated = ArrayList<AntLogEntry>(minOf(_logs.value.size + 1, MAX_LOGS))
        updated.add(entry)
        val limit = MAX_LOGS - 1
        val current = _logs.value
        for (i in 0 until minOf(current.size, limit)) {
            updated.add(current[i])
        }
        _logs.value = updated
    }

    fun togglePause() {
        _isPaused.value = !_isPaused.value
    }

    fun clear() {
        _logs.value = emptyList()
    }

    fun exportAsText(): String {
        return _logs.value.joinToString("\n") {
            "[${it.timestamp}] [${it.category.label}] ${it.actor}: ${it.message}"
        }
    }
}
