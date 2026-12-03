package com.bikecam.hud

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import com.bikecam.telemetry.TelemetrySnapshot

/** Tile do mapa como [Bitmap] do Android. */
class BitmapImage(val bitmap: Bitmap) : HudImage {
    override val width: Int get() = bitmap.width
    override val height: Int get() = bitmap.height
}

/**
 * [HudCanvas] sobre um [Canvas] do Android (tela, quadro de vídeo, foto). Os Paints e Paths são
 * reaproveitados: NÃO é thread-safe. [canvas] precisa estar definido durante o desenho.
 */
class AndroidHudCanvas : HudCanvas {
    var canvas: Canvas? = null
    private val c: Canvas get() = checkNotNull(canvas) { "AndroidHudCanvas sem Canvas" }

    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply { typeface = HudFonts.numbers }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeJoin = Paint.Join.ROUND
        strokeCap = Paint.Cap.ROUND
    }
    // Opacos: os tiles se sobrepõem meio pixel, e com transparência a emenda apareceria.
    /** Ruas quase sem cor e bem escurecidas: ficam de fundo, sob a linha clara da trilha. */
    private val mutedTilePaint = tilePaint(saturation = 0.25f, r = 0.5f, g = 0.52f, b = 0.5f)

    /** Satélite com as cores, só um pouco escurecido para o HUD continuar legível. */
    private val naturalTilePaint = tilePaint(saturation = 0.9f, r = 0.75f, g = 0.75f, b = 0.75f)

    private fun tilePaint(saturation: Float, r: Float, g: Float, b: Float) = Paint(Paint.FILTER_BITMAP_FLAG).apply {
        colorFilter = ColorMatrixColorFilter(
            ColorMatrix().apply {
                setSaturation(saturation)
                postConcat(ColorMatrix().apply { setScale(r, g, b, 1f) })
            },
        )
    }
    private val rectF = RectF()
    private val srcRect = Rect()
    private val textBounds = Rect()
    private val path = Path()
    private val clip = Path()
    private val toPath = object : HudPath.Visitor {
        override fun moveTo(x: Float, y: Float) = path.moveTo(x, y)
        override fun lineTo(x: Float, y: Float) = path.lineTo(x, y)
        override fun cubicTo(x1: Float, y1: Float, x2: Float, y2: Float, x: Float, y: Float) = path.cubicTo(x1, y1, x2, y2, x, y)
        override fun close() = path.close()
    }

    private fun android(p: HudPath): Path {
        path.reset()
        p.visit(toPath)
        return path
    }

    override fun save() {
        c.save()
    }

    override fun restore() = c.restore()

    override fun rotate(degrees: Float, px: Float, py: Float) = c.rotate(degrees, px, py)

    override fun clipRect(left: Float, top: Float, right: Float, bottom: Float) {
        c.clipRect(left, top, right, bottom)
    }

    override fun clipRoundRect(left: Float, top: Float, right: Float, bottom: Float, radius: Float) {
        clip.reset()
        rectF.set(left, top, right, bottom)
        clip.addRoundRect(rectF, radius, radius, Path.Direction.CW)
        c.clipPath(clip)
    }

    override fun fillRect(left: Float, top: Float, right: Float, bottom: Float, color: Int) {
        fillPaint.color = color
        c.drawRect(left, top, right, bottom, fillPaint)
    }

    override fun fillRoundRect(left: Float, top: Float, right: Float, bottom: Float, radius: Float, color: Int) {
        fillPaint.color = color
        rectF.set(left, top, right, bottom)
        c.drawRoundRect(rectF, radius, radius, fillPaint)
    }

    override fun fillCircle(cx: Float, cy: Float, radius: Float, color: Int) {
        fillPaint.color = color
        c.drawCircle(cx, cy, radius, fillPaint)
    }

    override fun fillPath(path: HudPath, color: Int) {
        fillPaint.color = color
        c.drawPath(android(path), fillPaint)
    }

    override fun strokePath(path: HudPath, width: Float, color: Int) {
        stroke(width, color)
        c.drawPath(android(path), strokePaint)
    }

    override fun strokeLine(x0: Float, y0: Float, x1: Float, y1: Float, width: Float, color: Int) {
        stroke(width, color)
        c.drawLine(x0, y0, x1, y1, strokePaint)
    }

    override fun strokeArc(left: Float, top: Float, right: Float, bottom: Float, startDeg: Float, sweepDeg: Float, width: Float, color: Int) {
        stroke(width, color)
        rectF.set(left, top, right, bottom)
        c.drawArc(rectF, startDeg, sweepDeg, false, strokePaint)
    }

    private fun stroke(width: Float, color: Int) {
        strokePaint.strokeWidth = width
        strokePaint.color = color
    }

    override fun textWidth(text: String, size: Float): Float {
        textPaint.textSize = size
        return textPaint.measureText(text)
    }

    override fun digitHeight(size: Float): Float {
        textPaint.textSize = size
        textPaint.getTextBounds("0", 0, 1, textBounds)
        return textBounds.height().toFloat()
    }

    override fun drawText(
        text: String, x: Float, baseline: Float, size: Float, align: TextAlign, color: Int,
        shadowRadius: Float, shadowDy: Float, shadowColor: Int,
    ) {
        textPaint.textSize = size
        textPaint.textAlign = when (align) {
            TextAlign.LEFT -> Paint.Align.LEFT
            TextAlign.CENTER -> Paint.Align.CENTER
            TextAlign.RIGHT -> Paint.Align.RIGHT
        }
        textPaint.color = color
        textPaint.setShadowLayer(shadowRadius, 0f, shadowDy, shadowColor)
        c.drawText(text, x, baseline, textPaint)
        textPaint.clearShadowLayer()
    }

    override fun drawMapTile(
        image: HudImage, srcLeft: Int, srcTop: Int, srcRight: Int, srcBottom: Int,
        dstLeft: Float, dstTop: Float, dstRight: Float, dstBottom: Float, look: MapLook,
    ) {
        val bmp = (image as BitmapImage).bitmap
        val whole = srcLeft == 0 && srcTop == 0 && srcRight == bmp.width && srcBottom == bmp.height
        srcRect.set(srcLeft, srcTop, srcRight, srcBottom)
        rectF.set(dstLeft, dstTop, dstRight, dstBottom)
        c.drawBitmap(bmp, if (whole) null else srcRect, rectF, if (look == MapLook.NATURAL) naturalTilePaint else mutedTilePaint)
    }
}

/**
 * [HudRenderer] desenhando num [Canvas] do Android. Uma instância por thread, como o renderizador.
 * [bounds] recebe o retângulo de cada mostrador desenhado (para o editor).
 */
class AndroidHudRenderer(tiles: TileSource? = null) {
    private val renderer = HudRenderer(tiles)
    private val surface = AndroidHudCanvas()

    fun draw(
        canvas: Canvas, width: Float, height: Float, s: TelemetrySnapshot, layout: HudLayout,
        bounds: MutableMap<HudWidget, HudRect>? = null,
        waitForTilesMs: Long = 0L,
    ) {
        surface.canvas = canvas
        try {
            renderer.draw(surface, width, height, s, layout, bounds, waitForTilesMs)
        } finally {
            surface.canvas = null
        }
    }
}
