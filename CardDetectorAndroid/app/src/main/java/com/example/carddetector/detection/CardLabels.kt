package com.example.carddetector.detection

/** Formato legible de los códigos de carta ("Th" -> "10♥"). Lógica pura, probada con tests unitarios. */
object CardLabels {
    fun pretty(code: String): String {
        if (code.length != 2) return code
        val rank = if (code[0] == 'T') "10" else code[0].toString()
        val suit = when (code[1]) {
            'c' -> "♣"
            'd' -> "♦"
            'h' -> "♥"
            's' -> "♠"
            else -> "?"
        }
        return rank + suit
    }
}
