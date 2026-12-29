package io.github.clearfeed.web

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.ByteArrayOutputStream
import java.util.concurrent.TimeUnit
import kotlin.math.max
import kotlin.math.roundToInt

class WebImageFetcher(
    private val httpClient: OkHttpClient = defaultClient()
) {
    suspend fun fetchThumbnailJpeg(
        imageUrl: String,
        refererUrl: String? = null,
        userAgent: String? = null,
        cookie: String? = null
    ): ByteArray? = withContext(Dispatchers.IO) {
        val safeUrl = WebUrlPolicy.sanitizeImageUrl(imageUrl) ?: return@withContext null

        runCatching {
            val requestBuilder = Request.Builder()
                .url(safeUrl)
                .header("Accept", "image/avif,image/webp,image/apng,image/*,*/*;q=0.8")
                .header("Sec-Fetch-Dest", "image")
                .header("Sec-Fetch-Mode", "no-cors")
                .get()
            if (!refererUrl.isNullOrBlank()) {
                requestBuilder.header("Referer", refererUrl)
            }
            if (!userAgent.isNullOrBlank()) {
                requestBuilder.header("User-Agent", userAgent)
            }
            if (!cookie.isNullOrBlank()) {
                requestBuilder.header("Cookie", cookie)
            }

            val rawBytes = httpClient.newCall(requestBuilder.build()).execute().use { response ->
                if (!response.isSuccessful) return@use null
                val contentLength = response.body?.contentLength() ?: -1L
                if (contentLength > MAX_DOWNLOAD_BYTES) return@use null
                val stream = response.body?.byteStream() ?: return@use null
                val out = ByteArrayOutputStream()
                val buf = ByteArray(8192)
                var total = 0
                while (true) {
                    val read = stream.read(buf)
                    if (read == -1) break
                    total += read
                    if (total > MAX_DOWNLOAD_BYTES) return@use null
                    out.write(buf, 0, read)
                }
                out.toByteArray()
            } ?: return@runCatching null

            val decoded = BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size)
                ?: return@runCatching null

            val maxDim = max(decoded.width, decoded.height)
            val scaled = if (maxDim > MAX_THUMBNAIL_DIM_PX) {
                val ratio = MAX_THUMBNAIL_DIM_PX.toFloat() / maxDim.toFloat()
                val targetW = (decoded.width * ratio).roundToInt().coerceAtLeast(1)
                val targetH = (decoded.height * ratio).roundToInt().coerceAtLeast(1)
                Bitmap.createScaledBitmap(decoded, targetW, targetH, true)
            } else {
                decoded
            }

            try {
                val jpegOut = ByteArrayOutputStream()
                scaled.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, jpegOut)
                jpegOut.toByteArray()
            } finally {
                if (scaled !== decoded) {
                    scaled.recycle()
                }
                decoded.recycle()
            }
        }.getOrNull()
    }

    companion object {
        private const val MAX_DOWNLOAD_BYTES = 2 * 1024 * 1024
        private const val MAX_THUMBNAIL_DIM_PX = 512
        private const val JPEG_QUALITY = 75

        fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(6, TimeUnit.SECONDS)
            .readTimeout(6, TimeUnit.SECONDS)
            .build()
    }
}
