package com.sneha.videotracker.core

import okhttp3.Dns
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.dnsoverhttps.DnsOverHttps
import java.net.InetAddress
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit

/**
 * DNS-over-HTTPS for every app request (pages, player, plugin downloads). Some internet providers answer DNS for
 * blocked sites with a block address that then resets the connection; Chrome avoids that with "Secure DNS", and so
 * does this. The provider is switchable at runtime; if the secure lookup fails, the phone's normal DNS is used.
 */
object SecureDns : Dns {
    enum class Provider(val label: String) { CLOUDFLARE("Cloudflare (1.1.1.1)"), GOOGLE("Google (8.8.8.8)"), OFF("Off (phone's DNS)") }

    @Volatile var provider: Provider = Provider.CLOUDFLARE
    @Volatile var lastFallback: String? = null; private set

    private val bootstrapClient by lazy {
        OkHttpClient.Builder().connectTimeout(10, TimeUnit.SECONDS).readTimeout(10, TimeUnit.SECONDS).build()
    }
    private fun ips(vararg a: String) = a.map { InetAddress.getByName(it) } // literal IPs: no lookup happens

    private val cloudflare by lazy {
        DnsOverHttps.Builder().client(bootstrapClient).url("https://cloudflare-dns.com/dns-query".toHttpUrl())
            .bootstrapDnsHosts(ips("1.1.1.1", "1.0.0.1", "2606:4700:4700::1111", "2606:4700:4700::1001")).includeIPv6(true).build()
    }
    private val google by lazy {
        DnsOverHttps.Builder().client(bootstrapClient).url("https://dns.google/dns-query".toHttpUrl())
            .bootstrapDnsHosts(ips("8.8.8.8", "8.8.4.4", "2001:4860:4860::8888", "2001:4860:4860::8844")).includeIPv6(true).build()
    }

    /** Which provider a lookup for [hostname] uses: a plugin with request.network.secureDns forces one even when the setting is off. */
    fun providerFor(hostname: String): Provider {
        val forced = com.sneha.videotracker.core.plugin.Plugins.forcingSecureDns(hostname) ?: return provider
        return when (forced.secureDnsProvider) {
            "cloudflare" -> Provider.CLOUDFLARE
            "google" -> Provider.GOOGLE
            else -> if (provider == Provider.OFF) Provider.CLOUDFLARE else provider
        }
    }

    override fun lookup(hostname: String): List<InetAddress> {
        val used = providerFor(hostname)
        val doh = when (used) { Provider.CLOUDFLARE -> cloudflare; Provider.GOOGLE -> google; Provider.OFF -> null }
            ?: return Dns.SYSTEM.lookup(hostname)
        return try {
            doh.lookup(hostname).also { lastFallback = null }
        } catch (e: Exception) {
            // Secure DNS unreachable (e.g. blocked network or captive portal): fall back to the phone's DNS
            lastFallback = "${used.label} lookup failed for $hostname (${e.message}); used the phone's DNS"
            try { Dns.SYSTEM.lookup(hostname) } catch (u: UnknownHostException) { throw u }
        }
    }

    /** Short description for error details. */
    fun describe(host: String? = null): String = "Secure DNS: ${provider.label}" +
        (host?.let { h -> providerFor(h).takeIf { it != provider }?.let { " (plugin uses ${it.label} for $h)" } } ?: "") +
        (lastFallback?.let { " — $it" } ?: "")
}
