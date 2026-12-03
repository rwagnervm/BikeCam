package com.bikecam.hud

/** Ícones dos mostradores, em traço, numa grade de 24×24 (sintaxe de path do SVG). */
internal enum class HudIcon(data: String, val filled: Boolean = false) {
    SPEED("M5.6,18.4 A9,9 0 1 1 18.4,18.4 M12,12 L16.5,7.5 M11,12 A1,1 0 1 0 13,12 A1,1 0 1 0 11,12"),
    HEART("M12,20.5 C5,15.2 2.5,12.2 2.5,8.6 C2.5,5.8 4.7,3.8 7.3,3.8 C9.2,3.8 11,4.8 12,6.6 C13,4.8 14.8,3.8 16.7,3.8 C19.3,3.8 21.5,5.8 21.5,8.6 C21.5,12.2 19,15.2 12,20.5 Z"),
    POWER("M14.5,1.5 L5,13.6 L11,13.6 L9.3,22.5 L19,10 L12.8,10 Z", filled = true),
    CADENCE("M9,12 A3,3 0 1 0 15,12 A3,3 0 1 0 9,12 M4.6,17.2 A9,9 0 0 1 7,4.5 M3.6,4 L7.2,4.3 L6.8,8 M19.4,6.8 A9,9 0 0 1 17,19.5 M20.4,20 L16.8,19.7 L17.2,16"),
    DISTANCE("M3,7 L3,17 M21,7 L21,17 M5.5,12 L18.5,12 M8.5,9 L5.5,12 L8.5,15 M15.5,9 L18.5,12 L15.5,15"),
    TEMPERATURE("M9.5,14 L9.5,5 A2.5,2.5 0 0 1 14.5,5 L14.5,14 A4.5,4.5 0 1 1 9.5,14 Z M12,9 L12,18"),
    ALTITUDE("M1.5,19.5 L9,6 L13,13 L15.5,9.5 L22.5,19.5 Z"),
    GAIN("M3,20 L21,20 L21,8 Z M3,12 L11,5 M6.5,4.6 L11.3,4.6 L11.3,9.4"),
    AVERAGE("M4,12 A8,8 0 1 0 20,12 A8,8 0 1 0 4,12 M2.5,21.5 L21.5,2.5"),
    CLOCK("M3,12 A9,9 0 1 0 21,12 A9,9 0 1 0 3,12 M12,6.5 L12,12 L16,14.5");

    val path: HudPath = HudPath.parseSvg(data)
}
