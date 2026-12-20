package com.sidpatchy.sparrow.player

import io.ktor.http.Url

internal fun SavedConnection.localRoute(): String = localOverride.ifBlank { localEndpoint }

internal fun SavedConnection.remoteRoute(): String = remoteOverride.ifBlank { remoteEndpoint }

internal fun SavedConnection.routeCandidates(): List<String> {
    val routes = if (remoteOverride.isNotBlank()) listOf(localOverride, remoteOverride)
        else listOf(localRoute(), remoteRoute(), server)
    return routes.filter { it.isNotBlank() }.distinct()
}

internal fun validEndpoint(value: String): String {
    if (value.isBlank()) return ""
    require(value.trim().startsWith("http://") || value.trim().startsWith("https://")) {
        "Enter an HTTP or HTTPS server URL."
    }
    val url = Url(value.trim())
    require(
        url.host.isNotBlank() &&
            url.user == null &&
            url.password == null &&
            url.parameters.isEmpty() &&
            url.fragment.isEmpty()
    ) {
        "Enter a server URL without credentials or query parameters."
    }
    return value.trim().trimEnd('/')
}

internal fun isLocalRoute(url: String, identity: SavedConnection?): Boolean {
    if (identity?.localRoute()?.takeIf { it.isNotBlank() } == url) return true
    if (identity?.remoteRoute()?.takeIf { it.isNotBlank() } == url) return false
    val host = Url(url).host.lowercase().trim('[', ']')
    val labels = host.split('.')
    val parts = labels.mapNotNull { it.toIntOrNull() }
    return host == "localhost" ||
        host.endsWith(".local") ||
        host == "::1" ||
        host.startsWith("fc") && ':' in host ||
        host.startsWith("fd") && ':' in host ||
        host.startsWith("fe80:") ||
        labels.size == 4 &&
            parts.size == 4 &&
            parts.all { it in 0..255 } &&
            (parts[0] in setOf(10, 127) ||
                parts[0] == 192 && parts[1] == 168 ||
                parts[0] == 172 && parts[1] in 16..31 ||
                parts[0] == 169 && parts[1] == 254)
}
