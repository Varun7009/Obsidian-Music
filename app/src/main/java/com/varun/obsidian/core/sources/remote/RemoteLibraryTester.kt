package com.varun.obsidian.core.sources.remote

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Credentials
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.TimeUnit

object RemoteLibraryTester {

    private val httpClient = com.varun.obsidian.core.network.NetworkModule.sharedClient.newBuilder()
        .connectTimeout(6, TimeUnit.SECONDS)
        .readTimeout(8, TimeUnit.SECONDS)
        .callTimeout(12, TimeUnit.SECONDS)
        .build()

    suspend fun testWebDav(
        url: String,
        username: String = "",
        password: String = ""
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val raw = url.trim()
            require(raw.isNotBlank()) { "Server URL cannot be empty" }
            val fullUrl = if (raw.startsWith("http://", ignoreCase = true) || raw.startsWith("https://", ignoreCase = true)) {
                raw
            } else {
                "https://$raw"
            }

            val propfindXml = "<?xml version=\"1.0\" encoding=\"utf-8\"?><D:propfind xmlns:D=\"DAV:\"><D:allprop/></D:propfind>"
            val body = propfindXml.toRequestBody("application/xml; charset=utf-8".toMediaTypeOrNull())
            val requestBuilder = Request.Builder()
                .url(fullUrl)
                .method("PROPFIND", body)
                .header("Depth", "0")

            if (username.isNotBlank() || password.isNotBlank()) {
                requestBuilder.header("Authorization", Credentials.basic(username, password))
            }

            httpClient.newCall(requestBuilder.build()).execute().use { response ->
                when (response.code) {
                    in 200..299, 207 -> "Connected (HTTP ${response.code})"
                    401 -> throw IllegalStateException("Authentication failed: invalid username or password (HTTP 401)")
                    403 -> throw IllegalStateException("Access forbidden (HTTP 403)")
                    404 -> throw IllegalStateException("WebDAV folder not found (HTTP 404)")
                    else -> throw IllegalStateException("Server responded with HTTP ${response.code}")
                }
            }
        }
    }

    suspend fun testSmb(
        host: String,
        share: String,
        username: String = "",
        password: String = ""
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val cleanHost = host.trim().removePrefix("\\\\").removePrefix("//").substringBefore('/')
            val cleanShare = share.trim().removePrefix("\\\\").removePrefix("//").trim('/')
            require(cleanHost.isNotBlank()) { "Server Host / IP cannot be empty" }
            require(cleanShare.isNotBlank()) { "Share Name cannot be empty" }

            // Probe port 445 (SMB)
            val socket = Socket()
            try {
                socket.connect(InetSocketAddress(cleanHost, 445), 4000)
                "Connected: $cleanHost is reachable on port 445"
            } catch (e445: Exception) {
                // Fallback probe port 139 (NetBIOS)
                val socket139 = Socket()
                try {
                    socket139.connect(InetSocketAddress(cleanHost, 139), 3000)
                    "Connected: $cleanHost is reachable on port 139 (NetBIOS)"
                } catch (e139: Exception) {
                    throw IllegalStateException("Cannot reach '$cleanHost' on port 445 or 139: ${e445.message ?: "Connection timed out"}")
                } finally {
                    runCatching { socket139.close() }
                }
            } finally {
                runCatching { socket.close() }
            }
        }
    }
}
