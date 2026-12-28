package com.webcast.app.core

data class DiscoveredTv(
    val name: String,
    val host: String,
    val wsPort: Int = AppConfig.WS_PORT,
    val httpPort: Int = AppConfig.HTTP_PORT,
    val source: String = "LAN"
) {
    val endpoint: String get() = "$host:$wsPort"
}
