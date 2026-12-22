package com.alky.aide

import io.ktor.client.*
import io.ktor.client.engine.darwin.*
import io.ktor.client.plugins.*
import io.ktor.client.request.*
import io.ktor.client.statement.*
import io.ktor.http.*
import io.ktor.utils.io.*
import kotlinx.io.readString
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

private fun HttpRequestBuilder.modelHeaders(key: String, seconds: Int) {
    require(key.all { it.code in 33..126 }) { "API 密钥含无效字符" }
    if (key.isNotEmpty()) bearerAuth(key)
    timeout { requestTimeoutMillis = seconds * 1000L }
}

private fun HttpResponse.checkModel() {
    check(status.isSuccess()) {
        when (status.value) {
            401, 403 -> "认证失败，请检查 API 密钥和模型权限"
            404 -> "地址或模型不存在，请检查服务地址和模型 ID"
            429 -> "请求受限，请检查额度或稍后重试"
            400, 422 -> "模型拒绝参数，请检查模型 ID、工具调用和生成参数"
            in 300..399 -> "服务返回重定向，请填写最终地址"
            else -> "模型服务 HTTP ${status.value}"
        }
    }
}

internal object AppleModelHttp : ModelHttp {
    override suspend fun models(endpoint: String, key: String): List<String> {
        val url = modelEndpoint(endpoint).removeSuffix("/chat/completions") + "/models"
        return http.prepareGet(url) { modelHeaders(key, 25) }.execute { response ->
            response.checkModel()
            val raw = response.bodyAsChannel().readRemaining(2_000_001L).readString()
            require(raw.length <= 2_000_000) { "模型列表过大" }
            val items = Json.parseToJsonElement(raw).jsonObject["data"] as? JsonArray
            items.orEmpty().mapNotNull { (it as? JsonObject)?.value("id")?.takeIf(String::isNotBlank) }
                .distinct().sorted().also { check(it.isNotEmpty()) { "服务没有返回模型，请手动输入 ID" } }
        }
    }

    override suspend fun reply(profile: DirectProfile, key: String, payload: JsonObject,
        output: (String) -> Unit): JsonObject {
        check(!profile.needsKey || key.isNotEmpty()) { "请在模型服务中重新输入 API 密钥" }
        return http.preparePost(modelEndpoint(profile.endpoint)) {
            modelHeaders(key, profile.timeout)
            if (payload.value("stream") == "true") timeout {
                requestTimeoutMillis = Long.MAX_VALUE
                socketTimeoutMillis = profile.timeout * 1000L
            }
            contentType(ContentType.Application.Json)
            accept(if (payload.value("stream") == "true") ContentType.Text.EventStream else ContentType.Application.Json)
            setBody(payload.toString())
        }.execute { response ->
            response.checkModel()
            val result = ModelLines()
            val input = response.bodyAsChannel()
            val buffer = ByteArray(16384)
            val idle = profile.timeout * 1000L
            var progress = kotlin.time.TimeSource.Monotonic.markNow()
            while (!result.done) {
                val wait = idle - progress.elapsedNow().inWholeMilliseconds
                val count = kotlinx.coroutines.withTimeoutOrNull(wait) {
                    input.readAvailable(buffer, 0, buffer.size)
                } ?: error("模型响应超时，请重试")
                if (count < 0) break
                val before = result.remaining
                result.feed(buffer, count, output)
                if (before != result.remaining) progress = kotlin.time.TimeSource.Monotonic.markNow()
            }
            result.finish(output)
        }
    }
}
