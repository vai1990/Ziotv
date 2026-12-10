package com.example.stream

import android.content.Context
import android.os.Build
import com.example.R
import okhttp3.ConnectionSpec
import okhttp3.Dns
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.TlsVersion
import org.json.JSONObject
import java.io.BufferedInputStream
import java.net.Inet4Address
import java.net.InetAddress
import java.net.Socket
import java.net.URLEncoder
import java.net.UnknownHostException
import java.security.KeyStore
import java.security.cert.CertificateException
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager

/**
 * Provides full modern TLS 1.2 + official Root CA trust (ISRG Root X1/X2, Google Trust Services
 * GTS Root R1-R4, DigiCert Global Root G2, GlobalSign R3/R6) merged with the Android system trust
 * store on Android 5.1.1 / Fire OS 5 (API 22-25) where older OS root stores lack modern CAs.
 *
 * Security: Never disables SSL verification or hostname checks; validates chains strictly against
 * either the Android system CAs or the bundled official Mozilla/ISRG/Google/DigiCert root CAs.
 */
object LegacyTlsHelper {

    @Volatile
    private var cachedSocketFactory: SSLSocketFactory? = null

    @Volatile
    private var cachedTrustManager: X509TrustManager? = null

    @Volatile
    private var initialized: Boolean = false

    private val dohHttpClient: OkHttpClient by lazy {
        val builder = OkHttpClient.Builder()
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(5, TimeUnit.SECONDS)
        configureBuilder(builder, includeResilientDns = false)
        builder.build()
    }

    /**
     * IPv4-first + DoH fallback DNS resolver so Cloudflare Workers, Jio CDNs, and EPG servers
     * resolve reliably on Fire TV Stick and mobile ISPs with broken IPv6 or blocked DNS.
     */
    val resilientDns: Dns = object : Dns {
        override fun lookup(hostname: String): List<InetAddress> {
            try {
                val all = Dns.SYSTEM.lookup(hostname)
                val v4 = all.filterIsInstance<Inet4Address>()
                val v6 = all.filterNot { it is Inet4Address }
                val ordered = if (v4.isNotEmpty()) v4 + v6 else all
                if (ordered.isNotEmpty()) return ordered
            } catch (_: Exception) {
                // Fall back to DoH below
            }
            val dohIps = resolveViaDoh(hostname)
            if (dohIps.isNotEmpty()) return dohIps
            throw UnknownHostException("Unable to resolve host: $hostname")
        }
    }

    @Synchronized
    fun init(context: Context) {
        if (initialized) return
        initialized = true
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) return

        runCatching {
            val systemTm = loadSystemTrustManager()
            val bundledTm = loadBundledRootTrustManager(context.applicationContext)
            val compositeTm = CompositeX509TrustManager(listOfNotNull(systemTm, bundledTm))
            val sslContext = SSLContext.getInstance("TLSv1.2")
            sslContext.init(null, arrayOf(compositeTm), null)
            cachedTrustManager = compositeTm
            cachedSocketFactory = Tls12EnablingSocketFactory(sslContext.socketFactory)
        }
    }

    fun configureBuilder(
        builder: OkHttpClient.Builder,
        includeResilientDns: Boolean = true,
    ): OkHttpClient.Builder {
        if (includeResilientDns) {
            builder.dns(resilientDns)
        }
        val sf = cachedSocketFactory
        val tm = cachedTrustManager
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O && sf != null && tm != null) {
            val modernTls = ConnectionSpec.Builder(ConnectionSpec.MODERN_TLS)
                .tlsVersions(TlsVersion.TLS_1_2, TlsVersion.TLS_1_1)
                .build()
            val compatibleTls = ConnectionSpec.Builder(ConnectionSpec.COMPATIBLE_TLS)
                .tlsVersions(TlsVersion.TLS_1_2, TlsVersion.TLS_1_1, TlsVersion.TLS_1_0)
                .build()
            builder
                .sslSocketFactory(sf, tm)
                .connectionSpecs(listOf(modernTls, compatibleTls, ConnectionSpec.CLEARTEXT))
        }
        return builder
    }

    private fun loadSystemTrustManager(): X509TrustManager? {
        val factory = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
        factory.init(null as KeyStore?)
        return factory.trustManagers.filterIsInstance<X509TrustManager>().firstOrNull()
    }

    private fun loadBundledRootTrustManager(context: Context): X509TrustManager? {
        val certFactory = CertificateFactory.getInstance("X.509")
        val keyStore = KeyStore.getInstance(KeyStore.getDefaultType()).apply {
            load(null, null)
        }
        val pemText = context.resources.openRawResource(R.raw.modern_root_cas)
            .bufferedReader(Charsets.UTF_8)
            .use { it.readText() }
        val pemRegex = Regex(
            "-----BEGIN CERTIFICATE-----[\\s\\S]*?-----END CERTIFICATE-----"
        )
        var index = 0
        for (match in pemRegex.findAll(pemText)) {
            val blockBytes = match.value.toByteArray(Charsets.US_ASCII)
            runCatching {
                val cert = certFactory.generateCertificate(java.io.ByteArrayInputStream(blockBytes))
                keyStore.setCertificateEntry("modern_root_$index", cert)
                index++
            }
        }
        if (index == 0) return null
        val tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
        tmf.init(keyStore)
        return tmf.trustManagers.filterIsInstance<X509TrustManager>().firstOrNull()
    }

    private fun resolveViaDoh(hostname: String): List<InetAddress> {
        val encoded = URLEncoder.encode(hostname, "UTF-8")
        val endpoints = listOf(
            "https://1.1.1.1/dns-query?name=$encoded&type=A",
            "https://8.8.8.8/resolve?name=$encoded&type=A",
        )
        for (url in endpoints) {
            try {
                val req = Request.Builder()
                    .url(url)
                    .header("Accept", "application/dns-json")
                    .build()
                dohHttpClient.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) return@use
                    val body = resp.body?.string().orEmpty()
                    val answers = JSONObject(body).optJSONArray("Answer") ?: return@use
                    val list = ArrayList<InetAddress>()
                    for (i in 0 until answers.length()) {
                        val obj = answers.optJSONObject(i) ?: continue
                        if (obj.optInt("type") == 1) {
                            val ip = obj.optString("data").orEmpty().trim()
                            if (ip.isNotEmpty()) {
                                runCatching { InetAddress.getByName(ip) }.getOrNull()?.let { list.add(it) }
                            }
                        }
                    }
                    if (list.isNotEmpty()) return list
                }
            } catch (_: Exception) {
                // Try next DoH resolver
            }
        }
        return emptyList()
    }

    private class CompositeX509TrustManager(
        private val delegates: List<X509TrustManager>,
    ) : X509TrustManager {
        override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) {
            var lastError: CertificateException? = null
            for (tm in delegates) {
                try {
                    tm.checkClientTrusted(chain, authType)
                    return
                } catch (e: CertificateException) {
                    lastError = e
                }
            }
            throw lastError ?: CertificateException("Client certificate not trusted")
        }

        override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {
            var lastError: CertificateException? = null
            for (tm in delegates) {
                try {
                    tm.checkServerTrusted(chain, authType)
                    return
                } catch (e: CertificateException) {
                    lastError = e
                }
            }
            throw lastError ?: CertificateException("Server certificate not trusted")
        }

        override fun getAcceptedIssuers(): Array<X509Certificate> {
            val all = ArrayList<X509Certificate>()
            for (tm in delegates) {
                all.addAll(tm.acceptedIssuers)
            }
            return all.toTypedArray()
        }
    }

    private class Tls12EnablingSocketFactory(
        private val delegate: SSLSocketFactory,
    ) : SSLSocketFactory() {
        override fun getDefaultCipherSuites(): Array<String> = delegate.defaultCipherSuites
        override fun getSupportedCipherSuites(): Array<String> = delegate.supportedCipherSuites

        override fun createSocket(s: Socket?, host: String?, port: Int, autoClose: Boolean): Socket =
            enableTls12(delegate.createSocket(s, host, port, autoClose))

        override fun createSocket(host: String?, port: Int): Socket =
            enableTls12(delegate.createSocket(host, port))

        override fun createSocket(host: String?, port: Int, localHost: InetAddress?, localPort: Int): Socket =
            enableTls12(delegate.createSocket(host, port, localHost, localPort))

        override fun createSocket(host: InetAddress?, port: Int): Socket =
            enableTls12(delegate.createSocket(host, port))

        override fun createSocket(
            address: InetAddress?,
            port: Int,
            localAddress: InetAddress?,
            localPort: Int,
        ): Socket = enableTls12(delegate.createSocket(address, port, localAddress, localPort))

        private fun enableTls12(socket: Socket): Socket {
            if (socket is SSLSocket) {
                val supported = socket.supportedProtocols.orEmpty()
                val preferred = supported.filter { it == "TLSv1.2" || it == "TLSv1.1" || it == "TLSv1.3" }
                if (preferred.isNotEmpty()) {
                    socket.enabledProtocols = preferred.toTypedArray()
                }
            }
            return socket
        }
    }
}
