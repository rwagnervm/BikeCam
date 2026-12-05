package com.bikecam.pc

import com.bikecam.hud.HudCanvas
import com.bikecam.hud.HudImage
import com.bikecam.hud.HudLayout
import com.bikecam.hud.HudPath
import com.bikecam.hud.HudRenderer
import com.bikecam.hud.MapLook
import com.bikecam.hud.TextAlign
import com.bikecam.hud.TileSource
import com.bikecam.telemetry.TelemetrySnapshot
import org.jetbrains.skia.Canvas
import org.jetbrains.skia.ClipMode
import org.jetbrains.skia.ColorFilter
import org.jetbrains.skia.ColorMatrix
import org.jetbrains.skia.Data
import org.jetbrains.skia.Font
import org.jetbrains.skia.FontEdging
import org.jetbrains.skia.FontMgr
import org.jetbrains.skia.Image
import org.jetbrains.skia.FilterBlurMode
import org.jetbrains.skia.MaskFilter
import org.jetbrains.skia.Paint
import org.jetbrains.skia.PaintMode
import org.jetbrains.skia.PaintStrokeCap
import org.jetbrains.skia.PaintStrokeJoin
import org.jetbrains.skia.Path
import org.jetbrains.skia.PathBuilder
import org.jetbrains.skia.RRect
import org.jetbrains.skia.Rect
import org.jetbrains.skia.SamplingMode
import org.jetbrains.skia.Typeface

/** Tile do mapa como imagem do Skia. */
class SkiaImage(val image: Image) : HudImage {
    override val width: Int get() = image.width
    override val height: Int get() = image.height
}

/** A fonte dos números do HUD (Teko SemiBold), lida do recurso de core/hud, a mesma do celular. */
object SkiaFonts {
    val numbers: Typeface by lazy {
        val bytes = checkNotNull(SkiaFonts::class.java.getResourceAsStream("/com/bikecam/hud/teko_semibold.ttf")) {
            "fonte do HUD ausente"
        }.use { it.readBytes() }
        checkNotNull(FontMgr.default.makeFromData(Data.makeFromBytes(bytes))) { "fonte do HUD inválida" }
    }
}

/**
 * [HudCanvas] sobre um [Canvas] do Skia: o mesmo motor de desenho do Android, então o resultado
 * acompanha o do celular. Repete as escolhas do `AndroidHudCanvas` (pontas redondas, sombra do
 * texto, tom dos tiles). Os Paints são reaproveitados: NÃO é thread-safe.
 */
class SkiaHudCanvas : HudCanvas {
    var canvas: Canvas? = null
    private val c: Canvas get() = checkNotNull(canvas) { "SkiaHudCanvas sem Canvas" }

    private val font = Font(SkiaFonts.numbers, 12f).apply {
        isSubpixel = true
        edging = FontEdging.ANTI_ALIAS
    }
    private val textPaint = Paint().apply { isAntiAlias = true }
    private val fillPaint = Paint().apply { isAntiAlias = true }
    private val strokePaint = Paint().apply {
        isAntiAlias = true
        mode = PaintMode.STROKE
        strokeJoin = PaintStrokeJoin.ROUND
        strokeCap = PaintStrokeCap.ROUND
    }

    // Opacos: os tiles se sobrepõem meio pixel, e com transparência a emenda apareceria.
    private val mutedTilePaint = tilePaint(saturation = 0.25f, r = 0.5f, g = 0.52f, b = 0.5f)
    private val naturalTilePaint = tilePaint(saturation = 0.9f, r = 0.75f, g = 0.75f, b = 0.75f)

    private val builder = PathBuilder()
    private val toPath = object : HudPath.Visitor {
        override fun moveTo(x: Float, y: Float) { builder.moveTo(x, y) }
        override fun lineTo(x: Float, y: Float) { builder.lineTo(x, y) }
        override fun cubicTo(x1: Float, y1: Float, x2: Float, y2: Float, x: Float, y: Float) { builder.cubicTo(x1, y1, x2, y2, x, y) }
        override fun close() { builder.closePath() }
    }

    /** Desenha o [HudPath] convertido; o Path do Skia é nativo e é liberado logo depois. */
    private inline fun withPath(p: HudPath, draw: (Path) -> Unit) {
        builder.reset()
        p.visit(toPath)
        builder.detach().use(draw)
    }

    override fun save() {
        c.save()
    }

    override fun restore() {
        c.restore()
    }

    override fun rotate(degrees: Float, px: Float, py: Float) {
        c.translate(px, py)
        c.rotate(degrees)
        c.translate(-px, -py)
    }

    // Como no Android: clipRect sem suavização; clipPath (cantos arredondados) com.
    override fun clipRect(left: Float, top: Float, right: Float, bottom: Float) {
        c.clipRect(Rect.makeLTRB(left, top, right, bottom), ClipMode.INTERSECT, false)
    }

    override fun clipRoundRect(left: Float, top: Float, right: Float, bottom: Float, radius: Float) {
        c.clipRRect(RRect.makeLTRB(left, top, right, bottom, radius), ClipMode.INTERSECT, true)
    }

    override fun fillRect(left: Float, top: Float, right: Float, bottom: Float, color: Int) {
        fillPaint.color = color
        c.drawRect(Rect.makeLTRB(left, top, right, bottom), fillPaint)
    }

    override fun fillRoundRect(left: Float, top: Float, right: Float, bottom: Float, radius: Float, color: Int) {
        fillPaint.color = color
        c.drawRRect(RRect.makeLTRB(left, top, right, bottom, radius), fillPaint)
    }

    override fun fillCircle(cx: Float, cy: Float, radius: Float, color: Int) {
        fillPaint.color = color
        c.drawCircle(cx, cy, radius, fillPaint)
    }

    override fun fillPath(path: HudPath, color: Int) {
        fillPaint.color = color
        withPath(path) { c.drawPath(it, fillPaint) }
    }

    override fun strokePath(path: HudPath, width: Float, color: Int) {
        stroke(width, color)
        withPath(path) { c.drawPath(it, strokePaint) }
    }

    override fun strokeLine(x0: Float, y0: Float, x1: Float, y1: Float, width: Float, color: Int) {
        stroke(width, color)
        c.drawLine(x0, y0, x1, y1, strokePaint)
    }

    override fun strokeArc(left: Float, top: Float, right: Float, bottom: Float, startDeg: Float, sweepDeg: Float, width: Float, color: Int) {
        stroke(width, color)
        c.drawArc(left, top, right, bottom, startDeg, sweepDeg, false, strokePaint)
    }

    private fun stroke(width: Float, color: Int) {
        strokePaint.strokeWidth = width
        strokePaint.color = color
    }

    override fun textWidth(text: String, size: Float): Float {
        font.size = size
        return font.measureTextWidth(text)
    }

    override fun digitHeight(size: Float): Float {
        font.size = size
        return font.measureText("0").height
    }

    override fun drawText(
        text: String, x: Float, baseline: Float, size: Float, align: TextAlign, color: Int,
        shadowRadius: Float, shadowDy: Float, shadowColor: Int,
    ) {
        font.size = size
        val left = when (align) {
            TextAlign.LEFT -> x
            TextAlign.CENTER -> x - font.measureTextWidth(text) / 2f
            TextAlign.RIGHT -> x - font.measureTextWidth(text)
        }
        // Como o setShadowLayer do Android: o texto desfocado (só a máscara das letras) deslocado por
        // baixo, com sigma = raio × 0,57735 + 0,5. Um ImageFilter de sombra faria o mesmo desenho
        // numa camada à parte a cada texto, e custava 4 vezes mais no quadro 4K.
        if (shadowRadius > 0f && (shadowColor ushr 24) != 0) {
            shadowPaint.color = shadowColor
            shadowPaint.maskFilter = blur(shadowRadius * 0.57735f + 0.5f)
            c.drawString(text, left, baseline + shadowDy, font, shadowPaint)
        }
        textPaint.color = color
        c.drawString(text, left, baseline, font, textPaint)
    }

    private val shadowPaint = Paint().apply { isAntiAlias = true }
    private val blurs = HashMap<Float, MaskFilter>()

    private fun blur(sigma: Float): MaskFilter = blurs.getOrPut(sigma) { MaskFilter.makeBlur(FilterBlurMode.NORMAL, sigma) }

    override fun drawMapTile(
        image: HudImage, srcLeft: Int, srcTop: Int, srcRight: Int, srcBottom: Int,
        dstLeft: Float, dstTop: Float, dstRight: Float, dstBottom: Float, look: MapLook,
    ) {
        val img = (image as SkiaImage).image
        c.drawImageRect(
            img,
            Rect.makeLTRB(srcLeft.toFloat(), srcTop.toFloat(), srcRight.toFloat(), srcBottom.toFloat()),
            Rect.makeLTRB(dstLeft, dstTop, dstRight, dstBottom),
            SamplingMode.LINEAR,
            if (look == MapLook.NATURAL) naturalTilePaint else mutedTilePaint,
            true,
        )
    }

    private companion object {
        /** ColorMatrix.setSaturation do Android seguido de setScale(r, g, b, 1). */
        fun tilePaint(saturation: Float, r: Float, g: Float, b: Float): Paint {
            val inv = 1f - saturation
            val lr = 0.213f * inv
            val lg = 0.715f * inv
            val lb = 0.072f * inv
            val m = ColorMatrix(
                (lr + saturation) * r, lg * r, lb * r, 0f, 0f,
                lr * g, (lg + saturation) * g, lb * g, 0f, 0f,
                lr * b, lg * b, (lb + saturation) * b, 0f, 0f,
                0f, 0f, 0f, 1f, 0f,
            )
            return Paint().apply { colorFilter = ColorFilter.makeMatrix(m) }
        }
    }
}

/** [HudRenderer] desenhando num Canvas do Skia. Uma instância por thread, como o renderizador. */
class SkiaHudRenderer(tiles: TileSource? = null) {
    private val renderer = HudRenderer(tiles)
    private val surface = SkiaHudCanvas()

    fun draw(
        canvas: Canvas, width: Float, height: Float, s: TelemetrySnapshot, layout: HudLayout, waitForTilesMs: Long = 0L,
        bounds: MutableMap<com.bikecam.hud.HudWidget, com.bikecam.hud.HudRect>? = null,
    ) {
        surface.canvas = canvas
        try {
            renderer.draw(surface, width, height, s, layout, bounds, waitForTilesMs)
        } finally {
            surface.canvas = null
        }
    }
}
