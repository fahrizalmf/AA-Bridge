package dev.caraalink.youtube

import org.schabi.newpipe.extractor.downloader.Downloader
import org.schabi.newpipe.extractor.downloader.Request
import org.schabi.newpipe.extractor.downloader.Response
import org.schabi.newpipe.extractor.exceptions.ReCaptchaException
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/**
 * NewPipe Extractor's way onto the internet: plain HttpURLConnection, so no extra HTTP library.
 * Same idea as NewPipe's own DownloaderImpl: a desktop Firefox user agent, the request's own headers,
 * and HTTP 429 reported as the "reCaptcha" NewPipe expects.
 */
object YtDownloader : Downloader() {
    const val USER_AGENT = "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:140.0) Gecko/20100101 Firefox/140.0"

    @Throws(IOException::class, ReCaptchaException::class)
    override fun execute(request: Request): Response {
        val url = request.url()
        val connection = URL(url).openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = 15_000
            connection.readTimeout = 30_000
            connection.instanceFollowRedirects = true
            connection.requestMethod = request.httpMethod()
            connection.setRequestProperty("User-Agent", USER_AGENT)
            for ((name, values) in request.headers()) {
                // Several values for one header go out as one comma-separated line.
                if (values.isNotEmpty()) connection.setRequestProperty(name, values.joinToString(", "))
            }
            val body = request.dataToSend()
            if (body != null) {
                connection.doOutput = true
                connection.setFixedLengthStreamingMode(body.size)
                connection.outputStream.use { it.write(body) }
            }
            val code = connection.responseCode
            if (code == 429) throw ReCaptchaException("reCaptcha Challenge requested", url)
            val stream = if (code >= 400) connection.errorStream else connection.inputStream
            val text = stream?.use { String(it.readBytes(), Charsets.UTF_8) }
            val headers = connection.headerFields.filterKeys { it != null }.mapValues { it.value.orEmpty() }
            return Response(code, connection.responseMessage, headers, text, connection.url.toString())
        } finally {
            connection.disconnect()
        }
    }
}
