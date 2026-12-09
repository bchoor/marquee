package dev.icaruslab.marquee.marquee

import okhttp3.Credentials
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Response
import java.util.concurrent.ConcurrentHashMap

/**
 * A link that carries its login in the address (https://user:pass@host/..., as some add-ons'
 * links do) plays: OkHttp never turns that part into a login on its own, so the host answered 401
 * and every such source failed. The login moves into an Authorization header and out of the
 * address. A redirect to another host of the same site (a site handing a file to one of its
 * farms) keeps it; any other host never sees it. The login is never logged.
 */
object UrlLogin {
    /** Adds both halves to a client: the address is cleaned once, the header goes on every hop. */
    fun on(b: OkHttpClient.Builder): OkHttpClient.Builder {
        val logins = ConcurrentHashMap<String, String>()
        return b.addInterceptor { chain -> clean(chain, logins) }
            .addNetworkInterceptor { chain -> sign(chain, logins) }
    }

    // the last two labels of a host: members.example.com and its farms share example.com
    private fun site(host: String) = host.split('.').takeLast(2).joinToString(".")

    private fun clean(chain: Interceptor.Chain, logins: MutableMap<String, String>): Response {
        val req = chain.request()
        val url = req.url
        if (url.username.isEmpty()) return chain.proceed(req)
        logins[site(url.host)] = Credentials.basic(url.username, url.password)
        val bare = url.newBuilder().username("").password("").build()
        return chain.proceed(req.newBuilder().url(bare).build())
    }

    // every hop, redirects included: SerioussportSync's /resolve answers with a redirect whose
    // address carries the login, which the first half never sees
    private fun sign(chain: Interceptor.Chain, logins: MutableMap<String, String>): Response {
        var req = chain.request()
        if (req.url.username.isNotEmpty()) {
            logins[site(req.url.host)] = Credentials.basic(req.url.username, req.url.password)
            req = req.newBuilder().url(req.url.newBuilder().username("").password("").build()).build()
        }
        val login = logins[site(req.url.host)]
        if (login == null || req.header("Authorization") != null) return chain.proceed(req)
        return chain.proceed(req.newBuilder().header("Authorization", login).build())
    }
}
