package com.bikecam

import com.bikecam.hud.HudPath
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.hypot

class HudPathTest {
    /** Registra os comandos como texto e guarda os pontos das curvas. */
    private class Recorder : HudPath.Visitor {
        val ops = ArrayList<String>()
        val curvePoints = ArrayList<Pair<Float, Float>>()
        override fun moveTo(x: Float, y: Float) { ops += "M$x,$y" }
        override fun lineTo(x: Float, y: Float) { ops += "L$x,$y" }
        override fun cubicTo(x1: Float, y1: Float, x2: Float, y2: Float, x: Float, y: Float) {
            ops += "C"
            curvePoints += x to y
        }
        override fun close() { ops += "Z" }
    }

    private fun record(p: HudPath) = Recorder().also { p.visit(it) }

    @Test fun linesAndClose() {
        val r = record(HudPath.parseSvg("M1.5,19.5 L9,6 L13,13 Z"))
        assertEquals(listOf("M1.5,19.5", "L9.0,6.0", "L13.0,13.0", "Z"), r.ops)
    }

    @Test fun relativeHorizontalVerticalAndImplicitLineTo() {
        val r = record(HudPath.parseSvg("m2 3 4 5 h-1 v2 l1,1"))
        assertEquals(listOf("M2.0,3.0", "L6.0,8.0", "L5.0,8.0", "L5.0,10.0", "L6.0,11.0"), r.ops)
    }

    @Test fun cubicIsKept() {
        val r = record(HudPath.parseSvg("M12,20.5 C5,15.2 2.5,12.2 2.5,8.6"))
        assertEquals(listOf("M12.0,20.5", "C"), r.ops)
        assertEquals(2.5f to 8.6f, r.curvePoints.single())
    }

    @Test fun fullCircleFromTwoArcsStaysOnTheCircle() {
        // Mesma forma do ícone do relógio: dois semicírculos de raio 9 em volta de (12, 12).
        val p = HudPath.parseSvg("M3,12 A9,9 0 1 0 21,12 A9,9 0 1 0 3,12")
        val r = record(p)
        assertEquals("cada semicírculo vira duas cúbicas de 90°", 5, r.ops.size)
        for ((x, y) in r.curvePoints) assertEquals(9.0, hypot(x - 12.0, y - 12.0), 1e-4)
        assertEquals(3f to 12f, r.curvePoints.last())
    }

    @Test fun arcSweepDirectionAndRadiusScaling() {
        // Raio pequeno demais para as pontas: o SVG manda aumentar até caber (vira um semicírculo).
        val r = record(HudPath.parseSvg("M0,0 A1,1 0 0 1 10,0"))
        val mid = r.curvePoints.first()
        assertEquals(5.0, mid.first.toDouble(), 1e-4)
        assertEquals("sweep=1 passa por cima (y negativo)", -5.0, mid.second.toDouble(), 1e-4)
        assertEquals(10f to 0f, r.curvePoints.last())
    }

    @Test fun transformScalesAndTranslates() {
        val dst = HudPath()
        HudPath.parseSvg("M1,2 L3,4").transformTo(dst, 2f, 10f, 20f)
        assertEquals(listOf("M12.0,24.0", "L16.0,28.0"), record(dst).ops)
    }

    @Test fun resetReusesStorage() {
        val p = HudPath()
        repeat(1000) { p.lineTo(it.toFloat(), 0f) }
        p.reset()
        p.moveTo(1f, 1f)
        assertEquals(1, p.size)
        assertTrue(record(p).ops == listOf("M1.0,1.0"))
    }
}
