package com.example.carddetector.detection

import android.content.Context
import android.graphics.BitmapFactory
import org.opencv.android.Utils
import org.opencv.core.Core
import org.opencv.core.Mat
import org.opencv.core.Rect
import org.opencv.core.Scalar
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Reconocedor de cartas por Template Matching (OpenCV, TM_CCOEFF_NORMED) en dos etapas:
 *
 *  1. RANGO: 13 plantillas multiescala sobre la región; los picos se filtran con supresión de duplicados.
 *  2. PALO: junto a cada rango encontrado se buscan las 4 plantillas de palo, a la misma escala, en la
 *     zona situada justo debajo del rango.
 *
 * Por qué dos etapas: comparar el parche completo confunde cartas parecidas (6/8 o Qs/Qc se correlacionan
 * 0.95-0.97 entre sí). Rango y palo por separado se discriminan bien (ver tools/reference_matcher.py).
 *
 * Las plantillas rank_*.png / suit_*.png de assets/templates se derivan de las 52 cartas de assets/cards con
 * tools/build_templates.py. Los parámetros son idénticos a los de tools/reference_matcher.py.
 *
 * Seguimiento: las cartas ya encontradas se verifican cada fotograma en una ventana diminuta (milisegundos); la
 * búsqueda completa solo se repite si una carta desaparece o cambia, si cambia algo fuera de las cartas seguidas, o
 * cada RESCAN_EVERY fotogramas. Si el fotograma es idéntico al anterior se devuelve el resultado previo al instante.
 *
 * Hilo: NO es seguro entre hilos. Crear, usar y cerrar desde el mismo hilo (el hilo de trabajo del servicio).
 */
class CardMatcher(context: Context) : AutoCloseable {

    data class Detection(
        val code: String,       // p. ej. "Ah", "Td"
        val rankScore: Double,  // correlación del rango (0..1)
        val suitScore: Double,  // correlación del palo (0..1)
        val x: Int,             // esquina superior izquierda dentro de la región analizada
        val y: Int,
    ) {
        /** Puntuación conjunta: la más baja de las dos. */
        val score: Double get() = min(rankScore, suitScore)
    }

    private class Level(val ranks: Map<Char, Mat>, val suits: Map<Char, Mat>)

    /** Carta ya identificada y seguida entre fotogramas (coordenadas de la imagen de búsqueda). */
    private class Track(
        val code: String,
        val level: Int,
        val x: Int,
        val y: Int,
        val w: Int,
        val h: Int,
        val rankScore: Double,
        val suitScore: Double,
    )

    private class Candidate(
        val rank: Char,
        val score: Double,
        val x: Int,
        val y: Int,
        val w: Int,
        val h: Int,
        val level: Int,
    )

    private val levels: List<Level>
    private var lockedLevel = -1
    private var framesSinceFullSweep = 0
    private var closed = false

    private var tracks: List<Track> = emptyList()
    private var previous: Mat? = null
    private var lastDetections: List<Detection> = emptyList()
    private var lastCols = 0
    private var lastRows = 0
    private var sinceScan = 0
    private var pendingScan = false

    init {
        val baseRanks = RANKS.toList().associateWith { loadGray(context, "templates/rank_$it.png") }
        val baseSuits = SUITS.toList().associateWith { loadGray(context, "templates/suit_$it.png") }
        levels = LEVEL_HEIGHTS.map { height ->
            val s = height / REFERENCE_CROP_HEIGHT
            Level(
                ranks = baseRanks.mapValues { scaled(it.value, s) },
                suits = baseSuits.mapValues { scaled(it.value, s) },
            )
        }
        baseRanks.values.forEach { it.release() }
        baseSuits.values.forEach { it.release() }
    }

    /**
     * Busca cartas en [gray] (imagen en escala de grises, 8 bits). Devuelve las detecciones ordenadas
     * de izquierda a derecha. No modifica ni libera [gray].
     */
    fun detect(gray: Mat): List<Detection> {
        if (closed || gray.empty()) return emptyList()

        var search = gray
        var ownsSearch = false
        var factor = 1.0
        val longSide = max(gray.cols(), gray.rows())
        if (longSide > MAX_SEARCH_SIDE) {
            factor = MAX_SEARCH_SIDE.toDouble() / longSide
            search = Mat()
            Imgproc.resize(gray, search, Size(), factor, factor, Imgproc.INTER_AREA)
            ownsSearch = true
        }
        try {
            return detectIn(search, factor)
        } finally {
            if (ownsSearch) search.release()
        }
    }

    private fun detectIn(search: Mat, factor: Double): List<Detection> {
        if (search.cols() != lastCols || search.rows() != lastRows) {
            resetTracking() // región nueva o redimensionada: se olvida todo lo anterior
            lastCols = search.cols()
            lastRows = search.rows()
        }

        var changedOutside = false
        val prev = previous
        if (prev != null) {
            val diff = Mat()
            val mask = Mat()
            try {
                Core.absdiff(search, prev, diff)
                Imgproc.threshold(diff, mask, DIFF_PIXEL.toDouble(), 255.0, Imgproc.THRESH_BINARY)
                if (Core.countNonZero(mask) == 0 && !pendingScan && sinceScan < RESCAN_EVERY) {
                    sinceScan++
                    storePrevious(search)
                    return lastDetections // nada cambió: respuesta inmediata
                }
                // Los cambios dentro de las cartas seguidas no cuentan como "novedad": ya se verifican aparte.
                for (t in tracks) {
                    val pad = max(4, (TRACK_MARGIN * t.h).toInt())
                    val x0 = max(0, t.x - pad)
                    val y0 = max(0, t.y - pad)
                    val x1 = min(mask.cols(), t.x + t.w + pad)
                    val y1 = min(mask.rows(), t.y + t.h + pad)
                    if (x1 > x0 && y1 > y0) {
                        val area = mask.submat(Rect(x0, y0, x1 - x0, y1 - y0))
                        area.setTo(Scalar(0.0))
                        area.release()
                    }
                }
                val limit = max(MIN_CHANGED_PIXELS, (MIN_CHANGED_FRACTION * search.cols() * search.rows()).toInt())
                changedOutside = Core.countNonZero(mask) >= limit
            } finally {
                diff.release()
                mask.release()
            }
            if (changedOutside) pendingScan = true
        }

        var needScan = prev == null || tracks.isEmpty()
        val verified = ArrayList<Track>()
        if (!needScan) {
            for (t in tracks) {
                val v = verify(search, t)
                if (v == null) {
                    needScan = true
                    break
                }
                verified += v
            }
        }
        if (!needScan && ((pendingScan && sinceScan >= SCAN_GAP) || sinceScan >= RESCAN_EVERY)) needScan = true

        if (needScan) {
            tracks = scan(search)
            sinceScan = 0
            pendingScan = false
        } else {
            tracks = verified
            sinceScan++
        }

        val result = tracks
            .map { Detection(it.code, it.rankScore, it.suitScore, (it.x / factor).toInt(), (it.y / factor).toInt()) }
            .sortedWith(compareBy({ it.x }, { it.y }))
        lastDetections = result
        storePrevious(search)
        return result
    }

    /** Búsqueda completa (o por niveles vecinos si ya hay escala conocida) de rango + palo. */
    private fun scan(search: Mat): List<Track> {
        // Una vez localizadas cartas, la escala en pantalla no cambia: solo se prueban niveles vecinos
        // (3 de 12, ~2.7x más rápido). Cada FULL_SWEEP_EVERY búsquedas o sin detecciones, barrido completo.
        val full = lockedLevel < 0 || framesSinceFullSweep >= FULL_SWEEP_EVERY
        val levelRange = if (full) {
            levels.indices
        } else {
            max(0, lockedLevel - 1)..min(levels.lastIndex, lockedLevel + 1)
        }
        framesSinceFullSweep = if (full) 0 else framesSinceFullSweep + 1

        val candidates = ArrayList<Candidate>()
        for (li in levelRange) {
            for ((rank, tpl) in levels[li].ranks) {
                if (tpl.cols() > search.cols() || tpl.rows() > search.rows()) continue
                collectRankPeaks(search, rank, tpl, li, candidates)
            }
        }

        val found = ArrayList<Track>()
        for (c in suppressDuplicates(candidates)) {
            val suit = matchSuit(search, c.x, c.y, c.w, c.h, c.level) ?: continue
            found += Track("${c.rank}${suit.first}", c.level, c.x, c.y, c.w, c.h, c.score, suit.second)
        }
        lockedLevel = found.maxByOrNull { min(it.rankScore, it.suitScore) }?.level ?: -1
        return found
    }

    /** Comprueba en una ventana pequeña que la carta seguida sigue ahí (mismo rango y mismo palo). */
    private fun verify(search: Mat, t: Track): Track? {
        val tpl = levels[t.level].ranks[t.code[0]] ?: return null
        val m = max(4, (TRACK_MARGIN * t.h).toInt())
        val x0 = max(0, t.x - m)
        val y0 = max(0, t.y - m)
        val x1 = min(search.cols(), t.x + t.w + m)
        val y1 = min(search.rows(), t.y + t.h + m)
        if (x1 - x0 < tpl.cols() || y1 - y0 < tpl.rows()) return null

        val window = search.submat(Rect(x0, y0, x1 - x0, y1 - y0))
        val result = Mat()
        var rankScore = 0.0
        var nx = 0
        var ny = 0
        try {
            Imgproc.matchTemplate(window, tpl, result, Imgproc.TM_CCOEFF_NORMED)
            Core.patchNaNs(result, 0.0)
            val mm = Core.minMaxLoc(result)
            if (!mm.maxVal.isFinite() || mm.maxVal < RANK_THRESHOLD) return null
            rankScore = min(mm.maxVal, 1.0)
            nx = x0 + mm.maxLoc.x.toInt()
            ny = y0 + mm.maxLoc.y.toInt()
        } finally {
            result.release()
            window.release()
        }
        val suit = matchSuit(search, nx, ny, t.w, t.h, t.level) ?: return null
        if (suit.first != t.code[1]) return null // la carta cambió de palo: se pierde la pista
        return Track(t.code, t.level, nx, ny, t.w, t.h, rankScore, suit.second)
    }

    private fun storePrevious(search: Mat) {
        previous?.release()
        previous = search.clone()
    }

    private fun resetTracking() {
        tracks = emptyList()
        previous?.release()
        previous = null
        lastDetections = emptyList()
        sinceScan = 0
        pendingScan = false
        lockedLevel = -1
        framesSinceFullSweep = 0
    }

    /** Añade a [out] hasta MAX_PEAKS_PER_RANK picos de [tpl] por encima del umbral de rango. */
    private fun collectRankPeaks(search: Mat, rank: Char, tpl: Mat, level: Int, out: MutableList<Candidate>) {
        val result = Mat()
        try {
            Imgproc.matchTemplate(search, tpl, result, Imgproc.TM_CCOEFF_NORMED)
            Core.patchNaNs(result, 0.0)
            for (i in 0 until MAX_PEAKS_PER_RANK) {
                val mm = Core.minMaxLoc(result)
                if (!mm.maxVal.isFinite() || mm.maxVal < RANK_THRESHOLD) break
                val px = mm.maxLoc.x.toInt()
                val py = mm.maxLoc.y.toInt()
                out += Candidate(rank, min(mm.maxVal, 1.0), px, py, tpl.cols(), tpl.rows(), level)

                // Se anula el entorno del pico para que el siguiente máximo sea otra carta distinta.
                val x0 = max(0, px - tpl.cols() / 2)
                val y0 = max(0, py - tpl.rows() / 2)
                val x1 = min(result.cols(), px + tpl.cols() / 2 + 1)
                val y1 = min(result.rows(), py + tpl.rows() / 2 + 1)
                if (x1 <= x0 || y1 <= y0) break
                val region = result.submat(Rect(x0, y0, x1 - x0, y1 - y0))
                region.setTo(Scalar(-1.0))
                region.release()
            }
        } finally {
            result.release()
        }
    }

    /** De cada grupo de candidatos solapados (otros rangos/escalas sobre el mismo glifo) se queda el mejor. */
    private fun suppressDuplicates(candidates: List<Candidate>): List<Candidate> {
        val kept = ArrayList<Candidate>()
        for (c in candidates.sortedByDescending { it.score }) {
            val duplicate = kept.any { k ->
                val ix = max(0, min(c.x + c.w, k.x + k.w) - max(c.x, k.x))
                val iy = max(0, min(c.y + c.h, k.y + k.h) - max(c.y, k.y))
                val smaller = min(c.w * c.h, k.w * k.h).coerceAtLeast(1)
                ix.toDouble() * iy / smaller > NMS_OVERLAP
            }
            if (!duplicate) kept += c
        }
        return kept
    }

    /** Busca el palo bajo un rango en (x, y, w, h). Devuelve (letra del palo, puntuación) o null si ninguno supera el umbral. */
    private fun matchSuit(search: Mat, x: Int, y: Int, w: Int, h: Int, level: Int): Pair<Char, Double>? {
        val x0 = max(0, (x - 0.6 * w).toInt())
        val x1 = min(search.cols(), (x + 1.6 * w).toInt())
        val y0 = max(0, (y + 0.6 * h).toInt())
        val y1 = min(search.rows(), (y + 2.6 * h).toInt())
        if (x1 - x0 < 4 || y1 - y0 < 4) return null

        val window = search.submat(Rect(x0, y0, x1 - x0, y1 - y0))
        try {
            var bestSuit = ' '
            var bestScore = -1.0
            for ((suit, tpl) in levels[level].suits) {
                if (tpl.cols() > window.cols() || tpl.rows() > window.rows()) continue
                val result = Mat()
                try {
                    Imgproc.matchTemplate(window, tpl, result, Imgproc.TM_CCOEFF_NORMED)
                    Core.patchNaNs(result, 0.0)
                    val score = Core.minMaxLoc(result).maxVal
                    if (score.isFinite() && score > bestScore) {
                        bestScore = score
                        bestSuit = suit
                    }
                } finally {
                    result.release()
                }
            }
            return if (bestSuit != ' ' && bestScore >= SUIT_THRESHOLD) bestSuit to min(bestScore, 1.0) else null
        } finally {
            window.release()
        }
    }

    override fun close() {
        if (closed) return
        closed = true
        previous?.release()
        previous = null
        for (level in levels) {
            level.ranks.values.forEach { it.release() }
            level.suits.values.forEach { it.release() }
        }
    }

    private companion object {
        const val RANKS = "A23456789TJQK"
        const val SUITS = "cdhs"

        /** Alto aproximado (px, en la imagen de búsqueda) del recuadro de rango. 12 niveles, razón ~1.2. */
        val LEVEL_HEIGHTS = intArrayOf(14, 17, 20, 24, 29, 35, 42, 50, 60, 72, 86, 104)

        /** Alto en px del recorte de rango de la plantilla base ("A"); define la escala de cada nivel. */
        const val REFERENCE_CROP_HEIGHT = 153.0

        const val RANK_THRESHOLD = 0.80
        const val SUIT_THRESHOLD = 0.70
        const val MAX_PEAKS_PER_RANK = 3
        const val NMS_OVERLAP = 0.25

        /** Lado máximo de la imagen de búsqueda; las regiones mayores se reducen para acotar el coste de CPU. */
        const val MAX_SEARCH_SIDE = 720

        const val FULL_SWEEP_EVERY = 10

        // Seguimiento (idénticos a tools/reference_matcher.py)
        const val DIFF_PIXEL = 32
        const val MIN_CHANGED_FRACTION = 0.002
        const val MIN_CHANGED_PIXELS = 40
        const val TRACK_MARGIN = 0.35
        const val SCAN_GAP = 2
        const val RESCAN_EVERY = 12

        fun loadGray(context: Context, path: String): Mat {
            val bitmap = context.assets.open(path).use { BitmapFactory.decodeStream(it) }
                ?: error("No se pudo decodificar el asset $path")
            val rgba = Mat()
            try {
                Utils.bitmapToMat(bitmap, rgba)
                val gray = Mat()
                Imgproc.cvtColor(rgba, gray, Imgproc.COLOR_RGBA2GRAY)
                return gray
            } finally {
                rgba.release()
                bitmap.recycle()
            }
        }

        fun scaled(src: Mat, scale: Double): Mat {
            val w = max(4, (src.cols() * scale).roundToInt())
            val h = max(4, (src.rows() * scale).roundToInt())
            val dst = Mat()
            Imgproc.resize(src, dst, Size(w.toDouble(), h.toDouble()), 0.0, 0.0, Imgproc.INTER_AREA)
            return dst
        }
    }
}
