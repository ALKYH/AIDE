package com.alky.aide

import io.ktor.client.*
import io.ktor.client.engine.darwin.*
import io.ktor.client.plugins.*
import io.ktor.client.request.*
import io.ktor.client.statement.*
import io.ktor.http.*
import kotlinx.serialization.json.*

private val http by lazy {
    HttpClient(Darwin) {
        followRedirects = false
        install(HttpTimeout) {
            connectTimeoutMillis = 10000
            requestTimeoutMillis = 55000
        }
    }
}

internal fun appleRemote(address: String, token: String): RemoteProject {
    val base = bridgeAddress(address)
    require(token.length >= 24 && token.all { it.code in 33..126 }) { "请检查连接令牌" }
    return RemoteProject { operation, body ->
        val response = http.post("$base/v1/$operation") {
            contentType(ContentType.Application.Json)
            bearerAuth(token)
            setBody(body.toString())
        }
        val text = response.bodyAsText()
        val json = runCatching { Json.parseToJsonElement(text).jsonObject }.getOrNull()
        check(response.status.isSuccess() && json != null) {
            json?.value("error")?.takeIf { it.isNotBlank() } ?: "远程服务 HTTP ${response.status.value}"
        }
        json
    }
}
