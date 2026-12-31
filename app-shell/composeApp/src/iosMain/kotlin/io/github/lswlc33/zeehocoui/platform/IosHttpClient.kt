@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package io.github.lswlc33.zeehocoui.platform

import io.ktor.client.HttpClient
import io.ktor.client.engine.darwin.Darwin
import io.ktor.client.plugins.HttpTimeout
import platform.Foundation.NSURLRequestReloadIgnoringLocalCacheData

/** Transport owns bounded streaming and cancellation; this factory adds no retries or body buffering. */
fun createIosHttpClient(resourceSeconds: Long = 20): HttpClient = HttpClient(Darwin) {
    expectSuccess = false
    followRedirects = false
    // Deliberately no HttpRequestRetry, HttpCookies, HttpCache, or Logging plugins.
    install(HttpTimeout) {
        requestTimeoutMillis = resourceSeconds * 1000
        connectTimeoutMillis = 10_000
        socketTimeoutMillis = 20_000
    }
    engine {
        // Ktor's Darwin delegate declines native redirects; followRedirects=false also disables
        // its higher-level redirect plugin. NSURLSession cancellation follows the request Job.
        configureSession {
            HTTPShouldSetCookies = false
            HTTPCookieStorage = null
            URLCredentialStorage = null
            URLCache = null
            requestCachePolicy = NSURLRequestReloadIgnoringLocalCacheData
            timeoutIntervalForRequest = 20.0
            timeoutIntervalForResource = resourceSeconds.toDouble()
        }
    }
}
