package io.github.tvhtv.tif

import android.annotation.SuppressLint
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.database.Cursor
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.text.TextUtils
import android.util.Log
import androidx.tvprovider.media.tv.TvContractCompat
import androidx.tvprovider.media.tv.WatchNextProgram
import io.github.tvhtv.data.TvhApi
import io.github.tvhtv.ui.MainActivity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Half-watched recordings in Google TV's "Continue watching" row (Watch Next).
 * Google TV decides which apps' entries it actually shows.
 */
// tvprovider's builder/getter methods live on a library-restricted base class; calling them is
// the documented usage, but lint flags it (known false positive).
@SuppressLint("RestrictedApi")
object WatchNext {
    private const val TAG = "WatchNext"

    /** Deep link that opens a recording, resuming. Handled by MainActivity. */
    fun recordingUri(uuid: String, title: String): Uri =
        Uri.parse("tvhtv://recording/$uuid").buildUpon().appendQueryParameter("title", title).build()

    suspend fun update(
        context: Context,
        api: TvhApi,
        uuid: String,
        title: String,
        positionMs: Long,
        durationMs: Long,
        channelIcon: String?,
    ) = withContext(Dispatchers.IO) {
        try {
            if (positionMs <= 0 || durationMs <= 0) {
                remove(context, uuid)
                return@withContext
            }
            val details = api.idnode(uuid)
            val description = details["disp_description"]?.ifBlank { null } ?: details["disp_summary"]?.ifBlank { null }
                ?: details["disp_subtitle"].orEmpty()
            val episode = details["disp_subtitle"]?.takeIf { it.isNotBlank() && it != description }
            val poster = Posters.ensure(context, api, uuid, title, details["image"], details["channelname"], channelIcon)

            val intent = Intent(Intent.ACTION_VIEW, recordingUri(uuid, title), context, MainActivity::class.java)
            val builder = WatchNextProgram.Builder()
                .setWatchNextType(TvContractCompat.WatchNextPrograms.WATCH_NEXT_TYPE_CONTINUE)
                .setType(TvContractCompat.WatchNextPrograms.TYPE_TV_EPISODE)
                .setLastEngagementTimeUtcMillis(System.currentTimeMillis())
                .setLastPlaybackPositionMillis(positionMs.coerceAtMost(Int.MAX_VALUE.toLong()).toInt())
                .setDurationMillis(durationMs.coerceAtMost(Int.MAX_VALUE.toLong()).toInt())
                .setTitle(title)
                .setDescription(description)
                .setInternalProviderId(uuid)
                .setIntent(intent)
                .setPosterArtAspectRatio(TvContractCompat.PreviewProgramColumns.ASPECT_RATIO_16_9)
            episode?.let { builder.setEpisodeTitle(it) }
            poster?.let { builder.setPosterArtUri(it) }
            val values = builder.build().toContentValues()

            val existing = find(context, uuid)
            if (existing != null) {
                context.contentResolver.update(TvContractCompat.buildWatchNextProgramUri(existing), values, null, null)
            } else {
                context.contentResolver.insert(TvContractCompat.WatchNextPrograms.CONTENT_URI, values)
            }
        } catch (e: Exception) {
            Log.w(TAG, "update failed: ${e.message}")
        }
    }

    fun remove(context: Context, uuid: String) {
        runCatching {
            find(context, uuid)?.let { context.contentResolver.delete(TvContractCompat.buildWatchNextProgramUri(it), null, null) }
            Posters.delete(context, uuid)
        }.onFailure { Log.w(TAG, "remove failed: ${it.message}") }
    }

    private fun find(context: Context, uuid: String): Long? =
        context.contentResolver.query(TvContractCompat.WatchNextPrograms.CONTENT_URI, WatchNextProgram.PROJECTION, null, null, null)
            ?.use { c ->
                while (c.moveToNext()) {
                    val p = WatchNextProgram.fromCursor(c)
                    if (p.internalProviderId == uuid) return@use p.id
                }
                null
            }
}

/** Generates 16:9 poster cards for Watch Next, served to the launcher by [PosterProvider]. */
object Posters {
    private const val W = 640
    private const val H = 360

    private fun dir(context: Context) = File(context.cacheDir, "posters").apply { mkdirs() }
    private fun file(context: Context, uuid: String) = File(dir(context), uuid.filter { it.isLetterOrDigit() } + ".png")

    fun delete(context: Context, uuid: String) { file(context, uuid).delete() }

    suspend fun ensure(
        context: Context,
        api: TvhApi,
        uuid: String,
        title: String,
        image: String?,
        channelName: String?,
        channelIcon: String?,
    ): Uri? {
        val f = file(context, uuid)
        if (!f.exists()) {
            val background = image?.let { api.iconUrl(it) }?.let { runCatching { api.download(it) }.getOrNull() }?.decode()
            val logo = channelIcon?.let { api.iconUrl(it) }?.let { runCatching { api.download(it) }.getOrNull() }?.decode()
            val bmp = render(title, channelName, background, logo)
            f.outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
        return Uri.parse("content://${PosterProvider.AUTHORITY}/${f.name}")
    }

    private fun ByteArray.decode(): Bitmap? = BitmapFactory.decodeByteArray(this, 0, size)

    private fun render(title: String, channelName: String?, background: Bitmap?, logo: Bitmap?): Bitmap {
        val bmp = Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val p = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        if (background != null) {
            // centre-crop
            val scale = maxOf(W.toFloat() / background.width, H.toFloat() / background.height)
            val sw = (W / scale).toInt(); val sh = (H / scale).toInt()
            val sx = (background.width - sw) / 2; val sy = (background.height - sh) / 2
            c.drawBitmap(background, Rect(sx, sy, sx + sw, sy + sh), Rect(0, 0, W, H), p)
        } else {
            p.shader = LinearGradient(0f, 0f, W.toFloat(), H.toFloat(), Color.rgb(13, 71, 161), Color.rgb(16, 20, 24), Shader.TileMode.CLAMP)
            c.drawRect(0f, 0f, W.toFloat(), H.toFloat(), p)
            p.shader = null
        }
        // Scrim behind the text.
        p.shader = LinearGradient(0f, H * 0.35f, 0f, H.toFloat(), Color.TRANSPARENT, Color.argb(220, 0, 0, 0), Shader.TileMode.CLAMP)
        c.drawRect(0f, 0f, W.toFloat(), H.toFloat(), p)
        p.shader = null

        if (logo != null) {
            val maxW = 150f; val maxH = 84f
            val s = minOf(maxW / logo.width, maxH / logo.height)
            val w = logo.width * s; val h = logo.height * s
            val box = RectF(24f, 24f, 24f + w + 24f, 24f + h + 16f)
            p.color = Color.argb(160, 0, 0, 0)
            c.drawRoundRect(box, 12f, 12f, p)
            c.drawBitmap(logo, null, RectF(box.left + 12f, box.top + 8f, box.left + 12f + w, box.top + 8f + h), p)
        } else if (!channelName.isNullOrBlank()) {
            p.color = Color.WHITE; p.textSize = 30f; p.typeface = Typeface.DEFAULT_BOLD
            c.drawText(channelName, 28f, 60f, p)
        }

        p.color = Color.WHITE
        p.typeface = Typeface.DEFAULT_BOLD
        p.textSize = 44f
        val tp = android.text.TextPaint(p)
        val line = TextUtils.ellipsize(title, tp, W - 56f, TextUtils.TruncateAt.END).toString()
        c.drawText(line, 28f, H - 36f, p)
        return bmp
    }
}

/** Read-only provider so the launcher can load our generated poster images. */
class PosterProvider : ContentProvider() {
    override fun onCreate() = true

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor? {
        val ctx = context ?: return null
        val name = uri.lastPathSegment?.takeIf { it.matches(Regex("[A-Za-z0-9]+\\.png")) } ?: return null
        val f = File(File(ctx.cacheDir, "posters"), name)
        return if (f.exists()) ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY) else null
    }

    override fun getType(uri: Uri) = "image/png"
    override fun query(uri: Uri, p: Array<out String>?, s: String?, a: Array<out String>?, o: String?): Cursor? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, s: String?, a: Array<out String>?) = 0
    override fun update(uri: Uri, v: ContentValues?, s: String?, a: Array<out String>?) = 0

    companion object {
        const val AUTHORITY = "io.github.tvhtv.posters"
    }
}
