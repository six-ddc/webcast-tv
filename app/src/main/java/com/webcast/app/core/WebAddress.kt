package com.webcast.app.core

import android.net.Uri

/** Completes addresses the way people type them. */
object WebAddress {
    private val LOCAL_NAMES = setOf("localhost", "127.0.0.1", "0.0.0.0", "[::1]")
    private val IPV4 = Regex("\\d{1,3}(\\.\\d{1,3}){3}")

    /** Adds the scheme if it is missing. Local servers rarely support https. */
    fun complete(input: String): String {
        val text = input.trim()
        if (text.contains("://")) return text
        val host = text.substringBefore("/").substringBefore(":")
        return if (host in LOCAL_NAMES || IPV4.matches(host)) "http://$text" else "https://$text"
    }

    /** Points "localhost" at the device that sent the address, because that is where the page runs. */
    fun resolveLocalhost(url: String, senderHost: String?): String {
        val uri = Uri.parse(url)
        if (senderHost == null || uri.host !in LOCAL_NAMES) return url
        val port = if (uri.port > 0) ":${uri.port}" else ""
        return uri.buildUpon().encodedAuthority("$senderHost$port").build().toString()
    }
}
