package com.bikecam.hud

import android.content.Context
import android.graphics.Typeface
import android.util.Log
import java.io.File

/**
 * Fonte dos números do HUD: Teko SemiBold, só com o alfabeto latino (licença OFL em
 * `core/hud/src/main/resources/com/bikecam/hud/teko_OFL.txt`). Vem como recurso Java do `core/hud`,
 * a mesma cópia usada no computador; o Android só cria Typeface de arquivo, então ela é copiada uma
 * vez para a pasta do app. Carregada ao abrir o app, antes de qualquer [AndroidHudRenderer].
 */
object HudFonts {
    @Volatile var numbers: Typeface = Typeface.create("sans-serif-condensed", Typeface.BOLD)
        private set

    fun load(context: Context) {
        runCatching {
            val bytes = checkNotNull(HudFonts::class.java.getResourceAsStream(RESOURCE)) { "recurso $RESOURCE ausente" }.use { it.readBytes() }
            val file = File(context.noBackupFilesDir, "hud/teko_semibold.ttf")
            if (!file.isFile || file.length() != bytes.size.toLong()) {
                file.parentFile?.mkdirs()
                val tmp = File(file.path + ".tmp")
                tmp.writeBytes(bytes)
                check(tmp.renameTo(file)) { "não foi possível gravar $file" }
            }
            Typeface.createFromFile(file)
        }
            .onSuccess { numbers = it }
            .onFailure { Log.w("BikeCam.Hud", "fonte do HUD indisponível; usando a do sistema", it) }
    }

    private const val RESOURCE = "/com/bikecam/hud/teko_semibold.ttf"
}
