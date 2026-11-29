package com.example.carddetector.capture

import com.example.carddetector.detection.CardMatcher
import com.example.carddetector.detection.Region
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update

/**
 * Estado compartido entre el servicio de captura y la interfaz (mismo proceso).
 * Sobrevive a rotaciones y a que la pantalla principal deje de estar visible.
 */
object CaptureState {
    enum class Status { IDLE, RUNNING, ERROR_OPENCV, ERROR_START, BLANK_FRAME }

    data class State(
        val status: Status = Status.IDLE,
        val hand: List<CardMatcher.Detection> = emptyList(),
        val table: List<CardMatcher.Detection> = emptyList(),
        val handMs: Long = 0L,
        val tableMs: Long = 0L,
        val framesAnalyzed: Long = 0L,
    ) {
        val running: Boolean get() = status == Status.RUNNING || status == Status.BLANK_FRAME

        fun detections(region: Region): List<CardMatcher.Detection> = if (region == Region.HAND) hand else table
    }

    private val mutable = MutableStateFlow(State())
    val state: StateFlow<State> = mutable

    fun update(transform: (State) -> State) = mutable.update(transform)

    fun reset(status: Status = Status.IDLE) {
        mutable.value = State(status = status)
    }
}
