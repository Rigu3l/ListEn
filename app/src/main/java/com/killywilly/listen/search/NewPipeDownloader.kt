package com.killywilly.listen.search

import android.content.Context
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.RequestBody.Companion.toRequestBody
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.downloader.Downloader
import org.schabi.newpipe.extractor.downloader.Request
import org.schabi.newpipe.extractor.downloader.Response
import java.util.concurrent.TimeUnit

/**
 * OkHttp-backed [Downloader] for NewPipe Extractor.
 *
 * NewPipe does not ship an HTTP client: it delegates every fetch to whatever
 * `Downloader` subclass you hand to `NewPipe.init()`. This is that subclass.
 * One client instance is reused so connection pools and TLS sessions survive
 * across searches.
 */
class NewPipeDownloader(
    private val client: OkHttpClient
) : Downloader() {

    override fun execute(request: Request): Response {
        val method = request.httpMethod()
        val payload = request.dataToSend()

        val body = when {
            method.equals("POST", ignoreCase = true) ->
                (payload ?: ByteArray(0)).toRequestBody(POST_MEDIA_TYPE)
            method.equals("HEAD", ignoreCase = true) -> null
            else -> null
        }

        val builder = okhttp3.Request.Builder()
            .url(request.url())
            .method(method, body)

        request.headers().forEach { (name, values) ->
            values.forEach { value -> builder.addHeader(name, value) }
        }

        client.newCall(builder.build()).execute().use { response ->
            return Response(
                response.code,
                response.message,
                response.headers.toMultimap(),
                response.body?.string().orEmpty(),
                response.request.url.toString()
            )
        }
    }

    companion object {
        private val POST_MEDIA_TYPE = "application/x-www-form-urlencoded".toMediaType()

        fun buildClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .callTimeout(60, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .followRedirects(true)
            .followSslRedirects(true)
            .build()
    }
}

/**
 * `NewPipe.init()` is process-global and not thread-safe, so it runs exactly
 * once behind a double-checked lock. Cheap to call from anywhere.
 */
internal object NewPipeBootstrap {

    private val lock = Any()

    @Volatile
    private var ready = false

    fun ensure(@Suppress("UNUSED_PARAMETER") context: Context) {
        if (ready) return
        synchronized(lock) {
            if (ready) return
            NewPipe.init(NewPipeDownloader(NewPipeDownloader.buildClient()))
            ready = true
        }
    }
}
