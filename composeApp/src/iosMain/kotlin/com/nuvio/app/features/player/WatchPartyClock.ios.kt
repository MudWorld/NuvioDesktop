package com.nuvio.app.features.player

import platform.Foundation.NSCalendar
import platform.Foundation.NSCalendarUnitHour
import platform.Foundation.NSCalendarUnitMinute
import platform.Foundation.NSDate

internal actual fun localMinuteOfDay(): Int {
    val calendar = NSCalendar.currentCalendar
    val now = NSDate()
    val hour = calendar.component(NSCalendarUnitHour, fromDate = now)
    val minute = calendar.component(NSCalendarUnitMinute, fromDate = now)
    return (hour * 60 + minute).toInt()
}
