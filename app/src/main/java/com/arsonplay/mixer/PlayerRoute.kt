package com.arsonplay.mixer

internal fun playerRoute(input: Int, returnActive: Boolean, ownsReturn: Boolean): Int = when (input) {
    in 1..3 -> if (returnActive) 0 else input
    4 -> 4
    5 -> if (ownsReturn) 5 else 0
    else -> 0
}
