package com.nuvio.app.features.player

internal actual fun localMinuteOfDay(): Int {
    val now = java.time.LocalTime.now()
    return now.hour * 60 + now.minute
}
