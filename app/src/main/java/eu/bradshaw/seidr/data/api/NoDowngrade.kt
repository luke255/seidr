package eu.bradshaw.seidr.data.api

import okhttp3.Interceptor
import okhttp3.Response
import java.io.IOException

/**
 * Refuses a redirect from https to plain http: Subsonic's login is in every address, so following
 * one would put it on the wire for anyone to read. The other way (http to https) is fine. A
 * network interceptor, since those see each hop.
 */
object NoDowngrade : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val resp = chain.proceed(chain.request())
        if (resp.isRedirect && resp.request.isHttps) {
            val to = resp.header("Location")?.let { resp.request.url.resolve(it) }
            if (to != null && !to.isHttps) {
                resp.close()
                throw IOException("The server redirects from https to http")
            }
        }
        return resp
    }
}
