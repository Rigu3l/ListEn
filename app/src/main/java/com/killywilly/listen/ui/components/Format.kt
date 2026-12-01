package com.killywilly.listen.ui.components

import java.util.concurrent.TimeUnit

/** mm:ss for tracks under an hour, h:mm:ss past that. */
fun formatDuration(millis: Long): String {
    if (millis <= 0L) return "0:00"
    val hours = TimeUnit.MILLISECONDS.toHours(millis)
    val minutes = TimeUnit.MILLISECONDS.toMinutes(millis) % 60
    val seconds = TimeUnit.MILLISECONDS.toSeconds(millis) % 60
    return if (hours > 0) {
        String.format("%d:%02d:%02d", hours, minutes, seconds)
    } else {
        String.format("%d:%02d", minutes, seconds)
    }
}
