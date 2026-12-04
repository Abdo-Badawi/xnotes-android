package com.xnotes.canvas

/**
 * The chronological order in which a rebuilt [android.view.MotionEvent] must receive its samples.
 *
 * `MotionEvent.addBatch()` does not append a historical sample. It promotes the event's current
 * sample into history and makes the supplied sample the new current sample. A rebuilt event
 * therefore has to start from its oldest sample, then add the remaining historical samples in
 * ascending order, and add the original current sample last.
 *
 * This is pure Kotlin so the ordering can be tested without constructing a real Android
 * [android.view.MotionEvent]. It only chooses sources and times; the caller maps [CURRENT] to the
 * event's current coordinates. These tests do not prove the platform's `addBatch()` behaviour.
 */
internal object MotionSampleOrder {

    /** Source marker for the event's current sample, rather than an index into its history. */
    const val CURRENT = -1

    /**
     * Emits every sample source oldest-first, with the current sample last.
     *
     * [allowHistory] must be false for pointer-transition actions. `addBatch()` is only valid for
     * `ACTION_MOVE` and `ACTION_HOVER_MOVE`, so a transition is rebuilt from its current sample
     * alone even if the platform unexpectedly provided history.
     */
    inline fun forEach(
        historySize: Int,
        allowHistory: Boolean,
        historicalTime: (Int) -> Long,
        currentTime: Long,
        emit: (source: Int, eventTime: Long) -> Unit,
    ) {
        if (allowHistory) {
            var h = 0
            while (h < historySize) {
                emit(h, historicalTime(h))
                h++
            }
        }
        emit(CURRENT, currentTime)
    }
}
