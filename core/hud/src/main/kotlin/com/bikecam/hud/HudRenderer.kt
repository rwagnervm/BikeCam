package com.bikecam.hud

import com.bikecam.telemetry.TelemetrySnapshot
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Desenha o HUD num [HudCanvas]: o mesmo código serve para a tela, para os quadros do vídeo
 * (ao vivo e na renderização), para a foto carimbada e para o editor de layout, no celular e no
 * computador.
 *
 * Os mostradores não têm caixa de fundo: a leitura sobre a imagem vem da sombra dos textos e de um
 * contorno escuro nas linhas. As medidas são relativas a min(largura, altura), então o HUD tem a mesma
 * aparência em qualquer resolução. NÃO é thread-safe (os caminhos e retângulos são reutilizados): use
 * uma instância por thread. [tiles] pode ser compartilhado entre instâncias.
 */
class HudRenderer(private val tiles: TileSource? = null) {
    private val rect = HudRect()
    private val arcRect = HudRect()
    private val tileDst = HudRect()
    private val path = HudPath()
    private val iconPath = HudPath()
    private val clockFormat = SimpleDateFormat("HH:mm", Locale.getDefault())
    private val date = Date()
    private var theme = HudTheme.WHITE

    /** Canvas do desenho em andamento (só durante [draw]). */
    private lateinit var cv: HudCanvas

    /** Altura de um algarismo em relação ao tamanho da fonte (medida no primeiro desenho). */
    private var digitRatio = 0f

    /** Limites da última rota desenhada pelo traçado (percorrer 20 mil pontos a cada quadro seria desperdício). */
    private var fitTrack: TrackPath? = null
    private val fitBounds = DoubleArray(4)

    /** Instante ([nowMs]) até quando [drawTiles] pode esperar pelos tiles; 0 = não espera. */
    private var tileDeadlineMs = 0L

    /**
     * Desenha o HUD. Se [bounds] for informado, recebe o retângulo de cada mostrador desenhado
     * (usado pelo editor para saber em qual mostrador o dedo tocou).
     *
     * [waitForTilesMs] > 0 faz o mini-mapa esperar até esse tempo pelos tiles que ainda não estão
     * em memória. Só para desenhos únicos fora das threads de vídeo/UI (foto carimbada).
     */
    fun draw(
        canvas: HudCanvas, width: Float, height: Float, s: TelemetrySnapshot, layout: HudLayout,
        bounds: MutableMap<HudWidget, HudRect>? = null,
        waitForTilesMs: Long = 0L,
    ) {
        cv = canvas
        if (digitRatio == 0f) digitRatio = (canvas.digitHeight(100f) / 100f).takeIf { it > 0f } ?: 0.7f
        tileDeadlineMs = if (waitForTilesMs > 0) nowMs() + waitForTilesMs else 0L
        theme = layout.theme
        bounds?.clear()
        val u = minOf(width, height) / 100f
        // O perfil de ponta a ponta é pano de fundo: vai por baixo dos outros mostradores.
        for (p in layout.placements) if (p.style == HudStyle.WIDE) drawWidget(canvas, width, height, u, p, s, bounds)
        for (p in layout.placements) if (p.style != HudStyle.WIDE) drawWidget(canvas, width, height, u, p, s, bounds)
    }

    private fun drawWidget(
        c: HudCanvas, w: Float, h: Float, u: Float, p: WidgetPlacement, s: TelemetrySnapshot, bounds: MutableMap<HudWidget, HudRect>?,
    ) {
        if (!p.enabled) return
        when (p.widget) {
            HudWidget.SPEED -> meter(c, w, h, u, p, s.speedKmh?.let { fmt1(it) }, "00.0", "KM/H", HudIcon.SPEED, range(s.speedKmh, 0f, 60f))
            HudWidget.AVG_SPEED -> meter(c, w, h, u, p, s.avgSpeedKmh?.let { fmt1(it) }, "00.0", "KM/H", HudIcon.AVERAGE, range(s.avgSpeedKmh, 0f, 60f))
            HudWidget.HEART_RATE -> meter(
                c, w, h, u, p, s.heartRateBpm?.toString(), "000", "BPM", HudIcon.HEART, range(s.heartRateBpm?.toFloat(), 60f, 200f), stale = !s.hrConnected,
            )
            HudWidget.CADENCE -> meter(
                c, w, h, u, p, s.cadenceRpm?.toString(), "000", "RPM", HudIcon.CADENCE, range(s.cadenceRpm?.toFloat(), 0f, 120f), stale = !s.cscConnected,
            )
            HudWidget.POWER -> meter(c, w, h, u, p, s.powerW?.toString(), "000", "W", HudIcon.POWER, range(s.powerW?.toFloat(), 0f, 500f))
            HudWidget.DISTANCE -> {
                val done = fmt1((s.distanceM / 1000.0).toFloat())
                val total = s.routeDistanceM?.let { fmt1((it / 1000.0).toFloat()) }
                number(c, w, h, u, p, if (total != null) "$done/$total" else done, if (total != null) "$total/$total" else "00.0", "KM", HudIcon.DISTANCE)
            }
            HudWidget.ALTITUDE -> number(c, w, h, u, p, s.altitudeM?.let { fmt0(it.toFloat()) }, "000", "M", HudIcon.ALTITUDE)
            HudWidget.ELEVATION_GAIN -> number(c, w, h, u, p, s.elevationGainM?.let { fmt0(it.toFloat()) }, "000", "M", HudIcon.GAIN)
            HudWidget.TEMPERATURE -> number(c, w, h, u, p, s.temperatureC?.let { fmt0(it) }, "00", "°C", HudIcon.TEMPERATURE)
            HudWidget.CLOCK -> {
                date.time = if (s.epochMs > 0) s.epochMs else System.currentTimeMillis()
                number(c, w, h, u, p, clockFormat.format(date), "00:00", "", HudIcon.CLOCK)
            }
            HudWidget.GRADE -> grade(c, w, h, u, p, s.gradePercent)
            HudWidget.MAP -> miniMap(c, w, h, u, p, s)
            HudWidget.ROUTE -> routeShape(c, w, h, u, p, s)
            HudWidget.ELEVATION_PROFILE -> elevationProfile(c, w, h, u, p, s)
        }
        bounds?.put(p.widget, rect.copy())
    }

    private fun fmt0(v: Float) = v.roundToInt().toString()

    private fun fmt1(v: Float) = String.format(Locale.US, "%.1f", v)

    // "-0.0" fica feio: abaixo de 0.05 em módulo mostra só "0.0".
    private fun gradeText(g: Float) = if (abs(g) < 0.05f) "0.0%" else String.format(Locale.US, "%+.1f%%", g)

    private fun range(v: Float?, min: Float, max: Float): Float = if (v == null) 0f else ((v - min) / (max - min)).coerceIn(0f, 1f)

    // ---- Números ----

    private fun meter(
        c: HudCanvas, w: Float, h: Float, u: Float, p: WidgetPlacement,
        value: String?, template: String, unit: String, icon: HudIcon, fraction: Float, stale: Boolean = false,
    ) = when (p.style) {
        HudStyle.BAR -> bar(c, w, h, u, p, value, template, unit, icon, fraction, stale)
        HudStyle.GAUGE, HudStyle.ARC -> gauge(c, w, h, u, p, value, unit, icon, fraction, stale)
        else -> number(c, w, h, u, p, value, template, unit, icon, stale)
    }

    /**
     * Ícone, número e unidade em linha. [template] reserva a largura do número, para o mostrador não
     * andar de lado quando a quantidade de algarismos muda. [stale] apaga o ícone (sensor sem conexão).
     */
    private fun number(
        c: HudCanvas, w: Float, h: Float, u: Float, p: WidgetPlacement,
        value: String?, template: String, unit: String, icon: HudIcon, stale: Boolean = false,
    ) {
        val d = DIGIT_U * u * p.scale
        val text = value ?: NO_VALUE
        val unitH = d * 0.42f
        val iconSize = d * 0.95f
        val valueX = iconSize + d * 0.22f
        val valueW = maxOf(textWidth(text, d), textWidth(template, d))
        val unitW = if (unit.isEmpty()) 0f else d * 0.14f + textWidth(unit, unitH)
        place(w, h, u, p, valueX + valueW + unitW, d)
        val x = rect.left
        val base = rect.bottom
        icon(c, icon, x, base - d / 2 - iconSize / 2, iconSize, if (stale) 90 else 255)
        text(c, text, x + valueX, base, d)
        if (unit.isNotEmpty()) text(c, unit, x + valueX + textWidth(text, d) + d * 0.14f, base, unitH)
    }

    /** Número com uma régua de traços embaixo, cheia até [fraction], e a unidade na terceira linha. */
    private fun bar(
        c: HudCanvas, w: Float, h: Float, u: Float, p: WidgetPlacement,
        value: String?, template: String, unit: String, icon: HudIcon, fraction: Float, stale: Boolean,
    ) {
        val d = DIGIT_U * u * p.scale
        val text = value ?: NO_VALUE
        val unitH = d * 0.32f
        val iconSize = d * 0.62f
        val x0 = iconSize + d * 0.18f
        val valueW = maxOf(textWidth(text, d), textWidth(template, d), d * 1.5f)
        val barH = d * 0.15f
        place(w, h, u, p, x0 + valueW, d * 1.12f + barH + d * 0.12f + unitH)
        val x = rect.left + x0
        val base = rect.top + d
        icon(c, icon, rect.left, base - d * 0.9f, iconSize, if (stale) 90 else 255)
        text(c, text, x, base, d)
        val top = base + d * 0.12f
        val step = valueW / BAR_TICKS
        for (i in 0 until BAR_TICKS) {
            val on = i < fraction * BAR_TICKS
            val l = x + i * step
            c.fillRect(l - step * 0.12f, top - step * 0.12f, l + step * 0.74f, top + barH + step * 0.2f, argb(if (on) 130 else 60, BLACK))
            c.fillRect(l, top, l + step * 0.62f, top + barH, if (on) theme.meter else argb(60, WHITE))
        }
        text(c, unit, x, rect.bottom, unitH)
    }

    /** Número no meio de um arco de 240°, de traços ([HudStyle.GAUGE]) ou liso ([HudStyle.ARC]). */
    private fun gauge(
        c: HudCanvas, w: Float, h: Float, u: Float, p: WidgetPlacement,
        value: String?, unit: String, icon: HudIcon, fraction: Float, stale: Boolean,
    ) {
        val r = GAUGE_R_U * u * p.scale
        place(w, h, u, p, 2 * r, r * 1.62f)
        val cx = rect.centerX
        val cy = rect.top + r
        val alpha = if (stale) 90 else 255
        if (p.style == HudStyle.GAUGE) {
            val inner = r * 0.79f
            for (i in 0 until GAUGE_TICKS) {
                val on = i < fraction * GAUGE_TICKS
                val a = Math.toRadians((GAUGE_START + GAUGE_SWEEP * i / (GAUGE_TICKS - 1)).toDouble())
                val dx = cos(a).toFloat()
                val dy = sin(a).toFloat()
                c.strokeLine(cx + dx * inner, cy + dy * inner, cx + dx * r * 0.965f, cy + dy * r * 0.965f, r * 0.075f, argb(if (on) 110 else 70, BLACK))
                c.strokeLine(
                    cx + dx * inner, cy + dy * inner, cx + dx * r * 0.965f, cy + dy * r * 0.965f, r * 0.05f,
                    if (on) theme.meter else argb(70, WHITE),
                )
            }
        } else {
            val sw = r * 0.14f
            arcRect.set(cx - r + sw / 2, cy - r + sw / 2, cx + r - sw / 2, cy + r - sw / 2)
            val a = arcRect
            c.strokeArc(a.left, a.top, a.right, a.bottom, GAUGE_START, GAUGE_SWEEP, sw, argb(110, BLACK))
            if (fraction > 0f) c.strokeArc(a.left, a.top, a.right, a.bottom, GAUGE_START, GAUGE_SWEEP * fraction, sw, theme.meter)
        }
        val iconSize = r * 0.3f
        icon(c, icon, cx - iconSize / 2, cy - r * 0.64f, iconSize, alpha)
        val text = value ?: NO_VALUE
        // Quatro caracteres (ex.: 23.4) não cabem no arco com a altura normal.
        val d = r * if (text.length > 3) 0.42f else 0.52f
        text(c, text, cx, cy + r * 0.28f, d, TextAlign.CENTER)
        text(c, unit, cx, cy + r * 0.56f, r * 0.18f, TextAlign.CENTER)
    }

    /** Inclinação com sinal e uma cunha que sobe ou desce conforme a via. */
    private fun grade(c: HudCanvas, w: Float, h: Float, u: Float, p: WidgetPlacement, grade: Float?) {
        val d = DIGIT_U * u * p.scale
        val text = grade?.let { gradeText(it) } ?: NO_VALUE
        val valueW = maxOf(textWidth(text, d), textWidth("+00.0%", d))
        val wedgeMax = d * 0.34f
        val labelH = d * 0.3f
        place(w, h, u, p, valueW, d + d * 0.18f + wedgeMax + d * 0.16f + labelH)
        text(c, text, rect.left, rect.top + d, d)
        val wedgeTop = rect.top + d * 1.18f
        val g = (grade ?: 0f).coerceIn(-WEDGE_MAX_GRADE, WEDGE_MAX_GRADE)
        val rise = wedgeMax * (abs(g) / WEDGE_MAX_GRADE).coerceAtLeast(0.15f)
        val bottom = wedgeTop + wedgeMax
        path.reset()
        path.moveTo(rect.left, bottom)
        path.lineTo(rect.right, bottom)
        path.lineTo(if (g < 0) rect.left else rect.right, bottom - rise)
        path.close()
        haloFill(c, path, d * 0.05f, theme.meter)
        text(c, "INCLINAÇÃO", rect.left, rect.bottom, labelH)
    }

    // ---- Texto, ícones e linhas com sombra ----

    /** Tamanho da fonte em que os algarismos têm [digitH] de altura. */
    private fun fontSize(digitH: Float) = digitH / digitRatio

    private fun textWidth(t: String, digitH: Float): Float = cv.textWidth(t, fontSize(digitH))

    private fun text(c: HudCanvas, t: String, x: Float, base: Float, digitH: Float, align: TextAlign = TextAlign.LEFT, color: Int = theme.text) {
        c.drawText(t, x, base, fontSize(digitH), align, color, maxOf(1.5f, digitH * 0.13f), digitH * 0.03f, SHADOW)
    }

    private fun icon(c: HudCanvas, icon: HudIcon, x: Float, y: Float, size: Float, alpha: Int) {
        icon.path.transformTo(iconPath, size / 24f, x, y)
        if (icon.filled) {
            haloFill(c, iconPath, size * 0.05f, argb(alpha, theme.text))
        } else {
            haloStroke(c, iconPath, size * 0.085f, argb(alpha, theme.text))
        }
    }

    /** Linha com contorno escuro (o setShadowLayer não vale para paths na GPU antes do Android 9). */
    private fun haloStroke(c: HudCanvas, path: HudPath, width: Float, color: Int) {
        c.strokePath(path, width * 1.9f, argb(alpha(color) * 90 / 255, BLACK))
        c.strokePath(path, width, color)
    }

    private fun haloFill(c: HudCanvas, path: HudPath, halo: Float, color: Int) {
        c.strokePath(path, halo * 2, argb(alpha(color) * 90 / 255, BLACK))
        c.fillPath(path, color)
    }

    private fun dot(c: HudCanvas, x: Float, y: Float, r: Float, color: Int = theme.marker) {
        c.fillCircle(x, y, r * 1.3f, argb(110, BLACK))
        c.fillCircle(x, y, r, color)
    }

    private fun argb(alpha: Int, rgb: Int) = (alpha shl 24) or (rgb and 0xFFFFFF)

    private fun alpha(color: Int) = color ushr 24

    private fun nowMs() = System.nanoTime() / 1_000_000

    // ---- Mapa e traçado ----

    /**
     * Mini-mapa com o norte para cima, centrado na posição atual: tiles do OSM (quando houver),
     * a trilha percorrida e uma seta na direção do movimento.
     */
    private fun miniMap(c: HudCanvas, w: Float, h: Float, u: Float, p: WidgetPlacement, s: TelemetrySnapshot) {
        val k = u * p.scale
        val size = MAP_SIZE_U * k
        place(w, h, u, p, size, size)
        val radius = if (p.style == HudStyle.SQUARE) 1.5f * k else size / 2
        c.fillRoundRect(rect.left, rect.top, rect.right, rect.bottom, radius, argb(110, BLACK))

        val lat = s.latitude
        val lon = s.longitude
        var drewTiles = false
        val cxPx = rect.centerX
        val cyPx = rect.centerY
        if (lat != null && lon != null) {
            val cx = Mercator.x(lon)
            val cy = Mercator.y(lat)
            // Mesma área no chão (MAP_SPAN_M de lado) em qualquer resolução.
            val unitsPerPx = MAP_SPAN_M / Mercator.metersPerUnit(lat) / size
            c.save()
            c.clipRoundRect(rect.left, rect.top, rect.right, rect.bottom, radius)
            drewTiles = drawTiles(c, cx, cy, unitsPerPx, cxPx, cyPx)
            if (s.route.count > 1) {
                trackToPath(s.route, cx, cy, unitsPerPx, cxPx, cyPx)
                haloStroke(c, path, 0.5f * k, argb(170, WHITE))
            }
            if (s.track.count > 0) {
                trackToPath(s.track, cx, cy, unitsPerPx, cxPx, cyPx)
                path.lineTo(cxPx, cyPx) // liga o último ponto gravado à posição atual
                haloStroke(c, path, 0.8f * k, theme.line)
            }
            c.restore()
            mapMarker(c, cxPx, cyPx, k, s.headingDeg)
        } else {
            text(c, "SEM GPS", cxPx, cyPx + 1f * k, 2f * k, TextAlign.CENTER)
        }
        val credit = tiles?.attribution
        if (drewTiles && credit != null) {
            val inset = if (p.style == HudStyle.SQUARE) 1f * k else 2.2f * k
            // No mapa redondo o texto tem de caber na corda do círculo àquela altura; crédito longo encolhe.
            val dy = (rect.bottom - inset - 0.5f * k) - cyPx
            val maxW = if (p.style == HudStyle.SQUARE) size - 2f * k else 2f * sqrt(maxOf(0f, radius * radius - dy * dy)) - 1f * k
            val h = 0.95f * k
            val w = textWidth(credit, h)
            text(c, credit, cxPx, rect.bottom - inset, if (w > maxW && w > 0f) h * maxW / w else h, TextAlign.CENTER, WHITE)
        }
    }

    /** Desenho da rota inteira, sem fundo: o trecho percorrido cheio, o resto apagado e um ponto na posição atual. */
    private fun routeShape(c: HudCanvas, w: Float, h: Float, u: Float, p: WidgetPlacement, s: TelemetrySnapshot) {
        val k = u * p.scale
        val full = if (s.route.count > 1) s.route else s.track
        if (full.count < 2) {
            place(w, h, u, p, 14f * k, 3f * k)
            text(c, "SEM ROTA", rect.left, rect.bottom, 2f * k)
            return
        }
        fit(full)
        val spanX = fitBounds[2] - fitBounds[0]
        val spanY = fitBounds[3] - fitBounds[1]
        val unitsPerPx = maxOf(spanX, spanY, 1e-9) / (ROUTE_SIZE_U * k)
        val pad = 1.2f * k // para a linha e o ponto não saírem do retângulo
        place(w, h, u, p, (spanX / unitsPerPx).toFloat() + 2 * pad, (spanY / unitsPerPx).toFloat() + 2 * pad)
        val cx = (fitBounds[0] + fitBounds[2]) / 2
        val cy = (fitBounds[1] + fitBounds[3]) / 2
        trackToPath(full, cx, cy, unitsPerPx, rect.centerX, rect.centerY)
        haloStroke(c, path, 0.45f * k, argb(150, WHITE))
        val lat = s.latitude
        val lon = s.longitude
        val x = lon?.let { rect.centerX + ((Mercator.x(it) - cx) / unitsPerPx).toFloat() }
        val y = lat?.let { rect.centerY + ((Mercator.y(it) - cy) / unitsPerPx).toFloat() }
        if (s.track.count > 0) {
            trackToPath(s.track, cx, cy, unitsPerPx, rect.centerX, rect.centerY)
            if (x != null && y != null) path.lineTo(x, y)
            haloStroke(c, path, 0.7f * k, theme.line)
        }
        if (x != null && y != null) dot(c, x, y, 0.95f * k)
    }

    private fun fit(t: TrackPath) {
        if (fitTrack === t) return
        fitTrack = t
        var x0 = t.x(0)
        var x1 = x0
        var y0 = t.y(0)
        var y1 = y0
        for (i in 1 until t.count) {
            x0 = minOf(x0, t.x(i)); x1 = maxOf(x1, t.x(i))
            y0 = minOf(y0, t.y(i)); y1 = maxOf(y1, t.y(i))
        }
        fitBounds[0] = x0; fitBounds[1] = y0; fitBounds[2] = x1; fitBounds[3] = y1
    }

    /**
     * Desenha os tiles do zoom ideal que já estão em memória (os que faltam são pedidos em segundo
     * plano). Tile ausente é coberto pelo pedaço correspondente de um tile de zoom menor que já
     * esteja em memória (mais borrado, mas nunca um buraco cinza). Com [tileDeadlineMs] definido,
     * espera pelos tiles antes de cair no fallback.
     */
    private fun drawTiles(c: HudCanvas, cx: Double, cy: Double, unitsPerPx: Double, cxPx: Float, cyPx: Float): Boolean {
        val t = tiles ?: return false
        val z = (ln(1.0 / (unitsPerPx * t.tileSizePx)) / ln(2.0)).roundToInt().coerceIn(1, MAX_ZOOM)
        val n = 1 shl z
        val tilePx = (1.0 / n / unitsPerPx).toFloat()
        val halfW = rect.width / 2.0 * unitsPerPx
        val halfH = rect.height / 2.0 * unitsPerPx
        val x0 = floor((cx - halfW) * n).toInt()
        val x1 = floor((cx + halfW) * n).toInt()
        val y0 = floor((cy - halfH) * n).toInt().coerceAtLeast(0)
        val y1 = floor((cy + halfH) * n).toInt().coerceAtMost(n - 1)
        val waiting = tileDeadlineMs > 0
        if (waiting) {
            // Primeiro enfileira todos (carregam em paralelo), depois espera cada um.
            for (ty in y0..y1) for (tx in x0..x1) t.tile(z, tx, ty)
        }
        var any = false
        for (ty in y0..y1) {
            for (tx in x0..x1) {
                val l = cxPx + ((tx.toDouble() / n - cx) / unitsPerPx).toFloat()
                val tp = cyPx + ((ty.toDouble() / n - cy) / unitsPerPx).toFloat()
                tileDst.set(l, tp, l + tilePx + 0.5f, tp + tilePx + 0.5f) // +0.5 px evita frestas entre tiles
                val img = if (waiting) {
                    t.await(z, tx, ty, (tileDeadlineMs - nowMs()).coerceAtLeast(0L))
                } else {
                    t.tile(z, tx, ty)
                }
                if (img != null) {
                    c.drawMapTile(img, 0, 0, img.width, img.height, tileDst.left, tileDst.top, tileDst.right, tileDst.bottom, t.look)
                    any = true
                } else if (drawParentTile(c, t, z, tx, ty)) {
                    any = true
                }
            }
        }
        return any
    }

    /** Usa a parte certa de um tile de zoom z-1..z-[MAX_PARENT_LEVELS] em memória no lugar de (z, x, y). */
    private fun drawParentTile(c: HudCanvas, t: TileSource, z: Int, x: Int, y: Int): Boolean {
        for (d in 1..MAX_PARENT_LEVELS) {
            val pz = z - d
            if (pz < 0) break
            val parent = t.peek(pz, x shr d, y shr d) ?: continue
            val sub = parent.width shr d
            if (sub <= 0) break
            val ox = (x - ((x shr d) shl d)) * sub
            val oy = (y - ((y shr d) shl d)) * sub
            c.drawMapTile(parent, ox, oy, ox + sub, oy + sub, tileDst.left, tileDst.top, tileDst.right, tileDst.bottom, t.look)
            return true
        }
        return false
    }

    /** Põe a trilha em [path], em pixels, com (cx, cy) caindo em (cxPx, cyPx). */
    private fun trackToPath(track: TrackPath, cx: Double, cy: Double, unitsPerPx: Double, cxPx: Float, cyPx: Float) {
        path.reset()
        var lastX = 0f
        var lastY = 0f
        for (i in 0 until track.count) {
            val x = cxPx + ((track.x(i) - cx) / unitsPerPx).toFloat()
            val y = cyPx + ((track.y(i) - cy) / unitsPerPx).toFloat()
            if (i == 0) {
                path.moveTo(x, y)
            } else {
                // Pontos a menos de ~1,5 px do anterior não mudam o desenho.
                if (abs(x - lastX) + abs(y - lastY) < 1.5f) continue
                path.lineTo(x, y)
            }
            lastX = x
            lastY = y
        }
    }

    private fun mapMarker(c: HudCanvas, x: Float, y: Float, k: Float, heading: Float?) {
        val r = 1.6f * k
        if (heading == null) {
            dot(c, x, y, r * 0.8f)
            return
        }
        c.save()
        c.rotate(heading, x, y) // mapa com norte para cima: a seta gira com o rumo
        path.reset()
        path.moveTo(x, y - r * 1.4f)
        path.lineTo(x + r, y + r)
        path.lineTo(x, y + r * 0.4f)
        path.lineTo(x - r, y + r)
        path.close()
        haloFill(c, path, 0.4f * k, theme.marker)
        c.restore()
    }

    // ---- Perfil de elevação ----

    /**
     * Perfil da rota inteira com um ponto, a altitude e a inclinação na posição atual. [HudStyle.COMPACT] é só a
     * linha; [HudStyle.WIDE] ocupa a largura do quadro, com a área preenchida (mais clara no trecho
     * já percorrido).
     */
    private fun elevationProfile(c: HudCanvas, w: Float, h: Float, u: Float, p: WidgetPlacement, s: TelemetrySnapshot) {
        val k = u * p.scale
        val wide = p.style == HudStyle.WIDE
        if (wide) {
            val boxH = PROFILE_H_U * k
            val top = (p.y * h - boxH / 2f).coerceIn(0f, maxOf(0f, h - boxH))
            rect.set(0f, top, w, top + boxH)
        } else {
            place(w, h, u, p, PROFILE_W_U * k, PROFILE_H_U * k)
        }
        val prof = s.elevationProfile
        if (prof == null) {
            text(c, "SEM ELEVAÇÃO", rect.left + 2f * k, rect.bottom - 1f * k, 2f * k)
            return
        }
        val span = maxOf(prof.maxAltitudeM - prof.minAltitudeM, MIN_PROFILE_RANGE_M)
        val cl = rect.left
        val cr = rect.right
        val ct = rect.top + 3.2f * k // espaço para o texto da altitude
        val cb = if (wide) rect.bottom - 2.2f * k else rect.bottom
        fun px(i: Int) = cl + (cr - cl) * i / (prof.size - 1)
        fun py(alt: Float) = cb - (alt - prof.minAltitudeM) / span * (cb - ct)
        fun line() {
            path.reset()
            for (i in 0 until prof.size) {
                if (i == 0) path.moveTo(px(i), py(prof.altitude(i))) else path.lineTo(px(i), py(prof.altitude(i)))
            }
        }

        val f = prof.fraction(s.distanceM)
        val mx = cl + (cr - cl) * f
        if (wide) {
            line()
            path.lineTo(cr, rect.bottom)
            path.lineTo(cl, rect.bottom)
            path.close()
            c.fillPath(path, argb(75, WHITE))
            c.save()
            c.clipRect(cl, rect.top, mx, rect.bottom)
            c.fillPath(path, argb(95, theme.line))
            line()
            haloStroke(c, path, 0.5f * k, theme.line)
            c.restore()
        } else {
            line()
            haloStroke(c, path, 0.4f * k, argb(170, WHITE))
            c.save()
            c.clipRect(cl, rect.top, mx, rect.bottom + k)
            haloStroke(c, path, 0.55f * k, theme.line)
            c.restore()
        }

        val fi = f * (prof.size - 1)
        val i0 = fi.toInt().coerceIn(0, prof.size - 1)
        val i1 = (i0 + 1).coerceAtMost(prof.size - 1)
        val alt = prof.altitude(i0) + (prof.altitude(i1) - prof.altitude(i0)) * (fi - i0)
        val my = py(alt)
        dot(c, mx, my, 0.95f * k)
        // O perfil é reamostrado (um ponto a cada centenas de metros numa rota longa): o número é o do instante.
        profileLabel(c, fmt0(s.altitudeM?.toFloat() ?: alt) + " M", s.gradePercent?.let { gradeText(it) }, mx, cl, cr, k) { from, to ->
            var peak = my - 1f * k
            val iFrom = ((from - cl) / (cr - cl) * (prof.size - 1)).toInt().coerceIn(0, prof.size - 1)
            val iTo = ((to - cl) / (cr - cl) * (prof.size - 1)).toInt().coerceIn(iFrom, prof.size - 1)
            for (i in iFrom..iTo) peak = minOf(peak, py(prof.altitude(i)))
            peak
        }
    }

    /**
     * Altitude à esquerda e inclinação à direita de um ponto separador que segue o marcador: cada texto
     * cresce para o seu lado, sem empurrar o outro. Sem inclinação, só a altitude, centrada. [peakAt] dá o
     * ponto mais alto da linha sob o texto, para ele não ficar em cima dela.
     */
    private inline fun profileLabel(
        c: HudCanvas, altitude: String, grade: String?, mx: Float, cl: Float, cr: Float, k: Float,
        peakAt: (Float, Float) -> Float,
    ) {
        val d = LABEL_U * k
        val gap = if (grade != null) 0.7f * k else 0f
        val left = if (grade != null) gap + maxOf(textWidth(altitude, d), textWidth("000 M", d)) else textWidth(altitude, d) / 2
        val right = if (grade != null) gap + maxOf(textWidth(grade, d), textWidth("+00.0%", d)) else left
        val edge = 0.5f * k
        val x = mx.coerceIn(cl + left + edge, maxOf(cl + left + edge, cr - right - edge))
        val base = peakAt(x - left, x + right) - 0.8f * k
        if (grade == null) {
            text(c, altitude, x, base, d, TextAlign.CENTER)
            return
        }
        text(c, altitude, x - gap, base, d, TextAlign.RIGHT)
        dot(c, x, base - d / 2, 0.3f * k, theme.text)
        text(c, grade, x + gap, base, d)
    }

    /** Põe em [rect] a caixa centrada na posição normalizada, mantida dentro do quadro. */
    private fun place(w: Float, h: Float, u: Float, p: WidgetPlacement, boxW: Float, boxH: Float) {
        val margin = 1.5f * u
        val left = (p.x * w - boxW / 2f).coerceIn(margin, maxOf(margin, w - boxW - margin))
        val top = (p.y * h - boxH / 2f).coerceIn(margin, maxOf(margin, h - boxH - margin))
        rect.set(left, top, left + boxW, top + boxH)
    }

    private companion object {
        const val NO_VALUE = "--"
        const val SHADOW = 0xB0000000.toInt()
        const val BLACK = 0xFF000000.toInt()
        const val WHITE = -1
        // Medidas em unidades de 1% do menor lado do quadro (antes da escala).
        /** Altura dos algarismos. */
        const val DIGIT_U = 5.4f
        const val LABEL_U = 1.7f
        const val GAUGE_R_U = 9f
        const val GAUGE_START = 150f
        const val GAUGE_SWEEP = 240f
        const val GAUGE_TICKS = 41
        const val BAR_TICKS = 26
        /** Inclinação (%) em que a cunha chega à altura máxima. */
        const val WEDGE_MAX_GRADE = 12f
        /** Diâmetro (ou lado) do mini-mapa. */
        const val MAP_SIZE_U = 22f
        /** Quantos metros no chão o mini-mapa mostra de lado a lado. */
        const val MAP_SPAN_M = 600.0
        const val MAX_ZOOM = 18
        /** Até quantos níveis de zoom acima procurar um tile para cobrir um que falta. */
        const val MAX_PARENT_LEVELS = 3
        /** Lado maior do traçado da rota. */
        const val ROUTE_SIZE_U = 24f
        const val PROFILE_W_U = 46f
        const val PROFILE_H_U = 13f
        /** Rota quase plana não vira montanha: o eixo mostra pelo menos isto de desnível. */
        const val MIN_PROFILE_RANGE_M = 20f
    }
}
