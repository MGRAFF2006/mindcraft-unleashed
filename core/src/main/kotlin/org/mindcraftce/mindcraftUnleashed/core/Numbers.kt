package org.mindcraftce.mindcraftUnleashed.core

import java.util.Locale
import kotlin.math.pow

fun Double.fixed(decimals: Int): String = String.format(Locale.ROOT, "%.${decimals}f", this)

fun Double.roundTo(decimals: Int): Double {
    val scale = 10.0.pow(decimals)
    return Math.round(this * scale) / scale
}
