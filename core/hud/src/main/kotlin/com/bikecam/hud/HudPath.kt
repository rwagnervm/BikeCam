package com.bikecam.hud

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

/**
 * Caminho (linhas e curvas cúbicas) independente de plataforma: o [HudCanvas] de cada uma o traduz
 * para o seu tipo de path. Reaproveitável com [reset], para não alocar a cada quadro.
 */
class HudPath {
    private var verbs = ByteArray(16)
    private var coords = FloatArray(64)

    /** Quantidade de comandos. */
    var size = 0
        private set
    private var coordCount = 0

    fun reset() {
        size = 0
        coordCount = 0
    }

    fun moveTo(x: Float, y: Float) = point(MOVE, x, y)

    fun lineTo(x: Float, y: Float) = point(LINE, x, y)

    fun cubicTo(x1: Float, y1: Float, x2: Float, y2: Float, x: Float, y: Float) {
        ensure(size + 1, coordCount + 6)
        verbs[size++] = CUBIC
        coords[coordCount++] = x1
        coords[coordCount++] = y1
        coords[coordCount++] = x2
        coords[coordCount++] = y2
        coords[coordCount++] = x
        coords[coordCount++] = y
    }

    fun close() {
        ensure(size + 1, coordCount)
        verbs[size++] = CLOSE
    }

    /** Percorre os comandos: [Visitor.cubicTo] recebe os dois pontos de controle e o ponto final. */
    fun visit(v: Visitor) {
        var c = 0
        for (i in 0 until size) {
            when (verbs[i]) {
                MOVE -> v.moveTo(coords[c], coords[c + 1]).also { c += 2 }
                LINE -> v.lineTo(coords[c], coords[c + 1]).also { c += 2 }
                CUBIC -> v.cubicTo(coords[c], coords[c + 1], coords[c + 2], coords[c + 3], coords[c + 4], coords[c + 5]).also { c += 6 }
                CLOSE -> v.close()
            }
        }
    }

    /** Copia para [dst] com escala e deslocamento (x' = x * scale + dx). */
    fun transformTo(dst: HudPath, scale: Float, dx: Float, dy: Float) {
        dst.reset()
        dst.ensure(size, coordCount)
        System.arraycopy(verbs, 0, dst.verbs, 0, size)
        for (i in 0 until coordCount step 2) {
            dst.coords[i] = coords[i] * scale + dx
            dst.coords[i + 1] = coords[i + 1] * scale + dy
        }
        dst.size = size
        dst.coordCount = coordCount
    }

    interface Visitor {
        fun moveTo(x: Float, y: Float)
        fun lineTo(x: Float, y: Float)
        fun cubicTo(x1: Float, y1: Float, x2: Float, y2: Float, x: Float, y: Float)
        fun close()
    }

    private fun point(verb: Byte, x: Float, y: Float) {
        ensure(size + 1, coordCount + 2)
        verbs[size++] = verb
        coords[coordCount++] = x
        coords[coordCount++] = y
    }

    private fun ensure(verbCount: Int, coordTotal: Int) {
        if (verbCount > verbs.size) verbs = verbs.copyOf(maxOf(verbCount, verbs.size * 2))
        if (coordTotal > coords.size) coords = coords.copyOf(maxOf(coordTotal, coords.size * 2))
    }

    companion object {
        private const val MOVE: Byte = 0
        private const val LINE: Byte = 1
        private const val CUBIC: Byte = 2
        private const val CLOSE: Byte = 3

        /**
         * Lê o atributo `d` de um path SVG: comandos M, L, H, V, C, A e Z, absolutos ou relativos.
         * Os arcos viram curvas cúbicas (até 90° cada).
         */
        fun parseSvg(d: String): HudPath = SvgPathParser(d).parse()
    }
}

private class SvgPathParser(private val d: String) {
    private val out = HudPath()
    private var pos = 0
    private var x = 0f
    private var y = 0f
    private var startX = 0f
    private var startY = 0f

    fun parse(): HudPath {
        var cmd = ' '
        while (true) {
            skipSeparators()
            if (pos >= d.length) break
            val ch = d[pos]
            if (ch.isLetter()) {
                cmd = ch
                pos++
                if (cmd == 'Z' || cmd == 'z') {
                    out.close()
                    x = startX
                    y = startY
                    continue
                }
            } else if (cmd == ' ') {
                throw IllegalArgumentException("path SVG sem comando no início: $d")
            }
            command(cmd)
            // Pares extras depois de um M são L implícitos.
            if (cmd == 'M') cmd = 'L' else if (cmd == 'm') cmd = 'l'
        }
        return out
    }

    private fun command(cmd: Char) {
        val rel = cmd.isLowerCase()
        val ox = if (rel) x else 0f
        val oy = if (rel) y else 0f
        when (cmd.uppercaseChar()) {
            'M' -> {
                x = ox + number(); y = oy + number()
                startX = x; startY = y
                out.moveTo(x, y)
            }
            'L' -> {
                x = ox + number(); y = oy + number()
                out.lineTo(x, y)
            }
            'H' -> {
                x = ox + number()
                out.lineTo(x, y)
            }
            'V' -> {
                y = oy + number()
                out.lineTo(x, y)
            }
            'C' -> {
                val x1 = ox + number(); val y1 = oy + number()
                val x2 = ox + number(); val y2 = oy + number()
                x = ox + number(); y = oy + number()
                out.cubicTo(x1, y1, x2, y2, x, y)
            }
            'A' -> {
                val rx = number(); val ry = number(); val rot = number()
                val large = flag(); val sweep = flag()
                val ex = ox + number(); val ey = oy + number()
                arc(x.toDouble(), y.toDouble(), rx.toDouble(), ry.toDouble(), rot.toDouble(), large, sweep, ex.toDouble(), ey.toDouble())
                x = ex; y = ey
            }
            else -> throw IllegalArgumentException("comando SVG não suportado '$cmd' em: $d")
        }
    }

    /** Arco elíptico do SVG em cúbicas (conversão da notação de pontas para a de centro, SVG 1.1 F.6.5). */
    private fun arc(x0: Double, y0: Double, rx0: Double, ry0: Double, rotDeg: Double, large: Boolean, sweep: Boolean, x1: Double, y1: Double) {
        if (x0 == x1 && y0 == y1) return
        var rx = abs(rx0)
        var ry = abs(ry0)
        if (rx == 0.0 || ry == 0.0) {
            out.lineTo(x1.toFloat(), y1.toFloat())
            return
        }
        val phi = Math.toRadians(rotDeg)
        val cosPhi = cos(phi)
        val sinPhi = sin(phi)
        val dx2 = (x0 - x1) / 2
        val dy2 = (y0 - y1) / 2
        val xp = cosPhi * dx2 + sinPhi * dy2
        val yp = -sinPhi * dx2 + cosPhi * dy2
        val lambda = xp * xp / (rx * rx) + yp * yp / (ry * ry)
        if (lambda > 1) {
            rx *= sqrt(lambda)
            ry *= sqrt(lambda)
        }
        val num = rx * rx * ry * ry - rx * rx * yp * yp - ry * ry * xp * xp
        val den = rx * rx * yp * yp + ry * ry * xp * xp
        val coef = (if (large == sweep) -1 else 1) * sqrt(maxOf(0.0, num / den))
        val cxp = coef * rx * yp / ry
        val cyp = -coef * ry * xp / rx
        val cx = cosPhi * cxp - sinPhi * cyp + (x0 + x1) / 2
        val cy = sinPhi * cxp + cosPhi * cyp + (y0 + y1) / 2
        val start = angle(1.0, 0.0, (xp - cxp) / rx, (yp - cyp) / ry)
        var delta = angle((xp - cxp) / rx, (yp - cyp) / ry, (-xp - cxp) / rx, (-yp - cyp) / ry)
        if (!sweep && delta > 0) delta -= 2 * PI else if (sweep && delta < 0) delta += 2 * PI

        val segments = ceil(abs(delta) / (PI / 2) - 1e-9).toInt().coerceAtLeast(1)
        val step = delta / segments
        val t = 4.0 / 3.0 * tan(step / 4)
        var a = start
        for (i in 0 until segments) {
            val b = a + step
            val (ax, ay) = point(cx, cy, rx, ry, cosPhi, sinPhi, a)
            val (adx, ady) = derivative(rx, ry, cosPhi, sinPhi, a)
            val (bx, by) = if (i == segments - 1) x1 to y1 else point(cx, cy, rx, ry, cosPhi, sinPhi, b)
            val (bdx, bdy) = derivative(rx, ry, cosPhi, sinPhi, b)
            out.cubicTo(
                (ax + t * adx).toFloat(), (ay + t * ady).toFloat(),
                (bx - t * bdx).toFloat(), (by - t * bdy).toFloat(),
                bx.toFloat(), by.toFloat(),
            )
            a = b
        }
    }

    private fun point(cx: Double, cy: Double, rx: Double, ry: Double, cosPhi: Double, sinPhi: Double, a: Double) =
        (cx + rx * cos(a) * cosPhi - ry * sin(a) * sinPhi) to (cy + rx * cos(a) * sinPhi + ry * sin(a) * cosPhi)

    private fun derivative(rx: Double, ry: Double, cosPhi: Double, sinPhi: Double, a: Double) =
        (-rx * sin(a) * cosPhi - ry * cos(a) * sinPhi) to (-rx * sin(a) * sinPhi + ry * cos(a) * cosPhi)

    private fun angle(ux: Double, uy: Double, vx: Double, vy: Double) = atan2(ux * vy - uy * vx, ux * vx + uy * vy)

    private fun skipSeparators() {
        while (pos < d.length && (d[pos].isWhitespace() || d[pos] == ',')) pos++
    }

    private fun number(): Float {
        skipSeparators()
        val start = pos
        if (pos < d.length && (d[pos] == '-' || d[pos] == '+')) pos++
        var dot = false
        while (pos < d.length) {
            val c = d[pos]
            if (c.isDigit()) {
                pos++
            } else if (c == '.' && !dot) {
                dot = true
                pos++
            } else if ((c == 'e' || c == 'E') && pos + 1 < d.length) {
                pos++
                if (d[pos] == '-' || d[pos] == '+') pos++
            } else {
                break
            }
        }
        require(pos > start) { "número esperado na posição $start de: $d" }
        return d.substring(start, pos).toFloat()
    }

    /** Flags dos arcos podem vir coladas ("0 1 1" ou "011"). */
    private fun flag(): Boolean {
        skipSeparators()
        require(pos < d.length && (d[pos] == '0' || d[pos] == '1')) { "flag de arco esperada na posição $pos de: $d" }
        return d[pos++] == '1'
    }
}
