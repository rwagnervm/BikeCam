package com.bikecam.gopro

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.media.ThumbnailUtils
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.Size
import androidx.core.net.toUri
import com.bikecam.Permissions
import com.bikecam.render.GoProChapters
import java.io.File
import java.util.Locale

/** Vídeos da GoPro no celular: os baixados pelo BikeCam e os da galeria (exportados pelo Quik, copiados por cabo…). */
object PhoneGoProVideos {
    /** Pasta dos vídeos baixados da câmera: `<pasta do app>/Movies/gopro/100GOPRO/GX010001.MP4`. */
    fun folder(context: Context): File = File(context.getExternalFilesDir(Environment.DIRECTORY_MOVIES) ?: context.filesDir, "gopro")

    fun target(context: Context, f: GoProFile): File = File(File(folder(context), f.dir), f.name)

    /** Pedaços de downloads interrompidos (retomáveis). */
    fun partials(context: Context): List<File> =
        folder(context).walkTopDown().filter { it.isFile && it.name.endsWith(".part") }.toList()

    fun galleryPermissions(): Array<String> = when {
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE ->
            arrayOf(Manifest.permission.READ_MEDIA_VIDEO, Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU -> arrayOf(Manifest.permission.READ_MEDIA_VIDEO)
        else -> arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
    }

    /** No Android 14+ basta o acesso parcial (só os vídeos que o usuário escolher). */
    fun canReadGallery(context: Context): Boolean = galleryPermissions().any { Permissions.has(context, it) }

    fun hasFullGallery(context: Context): Boolean = Permissions.has(context, galleryPermissions().first())

    /** Consulta bloqueante: use fora da thread principal. */
    fun list(context: Context): List<PhoneRecording> {
        val all = downloaded(context) + if (canReadGallery(context)) gallery(context) else emptyList()
        return PhoneVideoMatch.group(all)
    }

    private fun downloaded(context: Context): List<PhoneVideo> =
        folder(context).walkTopDown().filter { it.isFile && it.name.endsWith(".MP4", ignoreCase = true) }.mapNotNull { f ->
            val r = MediaMetadataRetriever()
            try {
                r.setDataSource(f.absolutePath)
                fun key(k: Int) = r.extractMetadata(k)?.toLongOrNull()
                PhoneVideo(
                    Uri.fromFile(f).toString(), f.name, f.length(),
                    PhoneVideoMatch.parseDate(r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DATE)) ?: f.lastModified(),
                    key(MediaMetadataRetriever.METADATA_KEY_DURATION) ?: 0L,
                    key(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toInt() ?: 0,
                    key(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toInt() ?: 0,
                    f,
                )
            } catch (e: Exception) {
                null
            } finally {
                r.release()
            }
        }.toList()

    private fun gallery(context: Context): List<PhoneVideo> {
        val c = MediaStore.Video.Media.EXTERNAL_CONTENT_URI
        val cols = arrayOf(
            MediaStore.Video.Media._ID, MediaStore.Video.Media.DISPLAY_NAME, MediaStore.Video.Media.SIZE,
            MediaStore.Video.Media.DATE_TAKEN, MediaStore.Video.Media.DATE_ADDED, MediaStore.Video.Media.DURATION,
            MediaStore.Video.Media.WIDTH, MediaStore.Video.Media.HEIGHT,
        )
        val out = ArrayList<PhoneVideo>()
        context.contentResolver.query(c, cols, "${MediaStore.Video.Media.DISPLAY_NAME} LIKE 'G%'", null, null)?.use { q ->
            while (q.moveToNext()) {
                val name = q.getString(1) ?: continue
                if (GoProChapters.parse(name) == null || !name.endsWith(".MP4", ignoreCase = true)) continue
                val taken = q.getLong(3).takeIf { it > 0 } ?: (q.getLong(4) * 1000)
                out += PhoneVideo(ContentUris.withAppendedId(c, q.getLong(0)).toString(), name, q.getLong(2), taken, q.getLong(5), q.getInt(6), q.getInt(7))
            }
        }
        return out
    }

    fun thumbnail(context: Context, v: PhoneVideo): Bitmap? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return null
        val size = Size(THUMB_W, THUMB_H)
        return runCatching {
            val file = v.file
            if (file != null) ThumbnailUtils.createVideoThumbnail(file, size, null) else context.contentResolver.loadThumbnail(v.uri.toUri(), size, null)
        }.getOrNull()
    }

    private const val THUMB_W = 320
    private const val THUMB_H = 180
}
