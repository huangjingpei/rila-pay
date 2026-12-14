package com.rilapay.demo.pay

import com.rilapay.demo.AppConfig
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.StandardCharsets
import java.util.UUID

/**
 * 请求签名适配器（契约 1.7 的待签内容由签名侧拼装）：
 *   METHOD + "\n" + PATH_WITH_QUERY + "\n" + X-Timestamp + "\n" + X-Nonce + "\n" + SHA256(body).hex
 *
 * 之所以不在 APK 内做 RSA 签名：调用方私钥不能进客户端包（01 §2.10）。
 * 生产环境由商户自建签名服务代签，客户端只上传待签要素。
 */
interface Signer {
    fun sign(method: String, pathWithQuery: String, timestamp: String, nonce: String, body: String): String
}

/** 本地 Stub 网关专用：固定占位签名，严禁用于生产。 */
class StubSigner : Signer {
    override fun sign(method: String, pathWithQuery: String, timestamp: String, nonce: String, body: String): String = "STUB"
}

/** 通过商户签名服务（BFF）代签，返回 base64(RSA-SHA256) 签名。 */
class HttpSignServiceSigner(private val url: String) : Signer {
    override fun sign(method: String, pathWithQuery: String, timestamp: String, nonce: String, body: String): String {
        require(url.isNotBlank()) { "signServiceUrl 未配置：生产必须提供代签服务（docs/06 阻塞点 B3）" }
        val payload = JSONObject()
            .put("method", method)
            .put("pathWithQuery", pathWithQuery)
            .put("timestamp", timestamp)
            .put("nonce", nonce)
            .put("body", body)

        val conn = URL(url).openConnection() as HttpURLConnection
        conn.requestMethod = "POST"
        conn.connectTimeout = AppConfig.TIMEOUT_CREATE_MS
        conn.readTimeout = AppConfig.TIMEOUT_CREATE_MS
        conn.doOutput = true
        conn.setRequestProperty("Content-Type", "application/json; charset=utf-8")
        writeBody(conn.outputStream, payload.toString())
        val status = conn.responseCode
        val text = readBody(conn, status)
        if (status != 200) throw IllegalStateException("签名服务返回 HTTP $status")
        return JSONObject(text).optString("signature").takeIf { it.isNotBlank() }
            ?: throw IllegalStateException("签名服务未返回 signature")
    }

    private fun writeBody(out: OutputStream, text: String) {
        out.use { it.write(text.toByteArray(StandardCharsets.UTF_8)) }
    }

    private fun readBody(conn: HttpURLConnection, status: Int): String {
        val stream = if (status in 200..299) conn.inputStream else conn.errorStream
        return BufferedReader(InputStreamReader(stream ?: return "", StandardCharsets.UTF_8)).use { it.readText() }
    }
}

object SignerFactory {
    fun create(): Signer = when (AppConfig.SIGN_MODE) {
        "signService" -> HttpSignServiceSigner(AppConfig.SIGN_SERVICE_URL)
        else -> StubSigner()
    }
}

/**
 * 统一支付接口客户端：只调用 /v1/payments 与 /v1/capabilities，
 * 不出现任何微信/支付宝专属路径（01 §2.5.1）。
 */
class UnifiedPayClient(
    private val baseUrl: String = AppConfig.BASE_URL,
    private val signer: Signer = SignerFactory.create()
) {

    fun createPayment(
        outTradeNo: String,
        channel: String,
        scene: String,
        amountFen: Long,
        subject: String,
        description: String? = null,
        openId: String? = null,
        clientIp: String? = null,
        expireAt: String? = null,
        attach: String? = null
    ): Payment {
        val body = JSONObject()
            .put("outTradeNo", outTradeNo)
            .put("channel", channel)
            .put("scene", scene)
            .put("amount", amountFen)
            .put("currency", "CNY")
            .put("subject", subject)
        description?.let { body.put("description", it) }
        openId?.let { body.put("openId", it) }
        clientIp?.let { body.put("clientIp", it) }
        expireAt?.let { body.put("expireAt", it) }
        attach?.let { body.put("attach", it) }

        val envelope = call("POST", "/v1/payments", null, body.toString(), AppConfig.TIMEOUT_CREATE_MS)
        val data = envelope.getJSONObject("data")
        return Payment.from(data.getJSONObject("payment"))
    }

    fun queryPayment(outTradeNo: String, refresh: Boolean = false): QueryResult {
        val query = if (refresh) mapOf("refresh" to "true") else null
        val envelope = call("GET", "/v1/payments/$outTradeNo", query, "", AppConfig.TIMEOUT_QUERY_MS)
        val data = envelope.getJSONObject("data")
        return QueryResult(
            payment = Payment.from(data.getJSONObject("payment")),
            stale = data.optBoolean("stale", false),
            queriedAt = data.optString("queriedAt").ifBlank { null }
        )
    }

    fun closePayment(outTradeNo: String, reason: String = "USER_CANCEL"): Payment {
        val body = JSONObject().put("reason", reason)
        val envelope = call("POST", "/v1/payments/$outTradeNo/close", null, body.toString(), AppConfig.TIMEOUT_CLOSE_MS)
        return Payment.from(envelope.getJSONObject("data").getJSONObject("payment"))
    }

    fun capabilities(): List<ChannelCapability> {
        val envelope = call("GET", "/v1/capabilities", null, "", AppConfig.TIMEOUT_CAPABILITY_MS)
        val channels = envelope.getJSONObject("data").getJSONArray("channels")
        val list = mutableListOf<ChannelCapability>()
        for (i in 0 until channels.length()) {
            val c = channels.getJSONObject(i)
            val scenesJson = c.optJSONArray("scenes")
            val scenes = mutableListOf<SceneCapability>()
            if (scenesJson != null) {
                for (j in 0 until scenesJson.length()) {
                    val s = scenesJson.getJSONObject(j)
                    scenes.add(
                        SceneCapability(
                            scene = s.optString("scene"),
                            available = s.optBoolean("available", false),
                            productName = s.optString("productName"),
                            reasonCode = s.optString("reasonCode").ifBlank { null },
                            reasonMessage = s.optString("reasonMessage").ifBlank { null }
                        )
                    )
                }
            }
            list.add(ChannelCapability(
                channel = c.optString("channel"),
                mode = c.optString("mode"),
                available = c.optBoolean("available", false),
                scenes = scenes
            ))
        }
        return list
    }

    private fun call(
        method: String,
        path: String,
        query: Map<String, String>?,
        body: String,
        timeoutMs: Int
    ): JSONObject {
        val queryString = query?.entries?.joinToString("&") { (k, v) -> "$k=$v" } ?: ""
        val pathWithQuery = if (queryString.isEmpty()) path else "$path?$queryString"
        val requestId = UUID.randomUUID().toString()
        val timestamp = (System.currentTimeMillis() / 1000).toString()
        val nonce = randomAlnum(32)
        val signature = signer.sign(method, pathWithQuery, timestamp, nonce, body)

        val conn = (URL(joinUrl(baseUrl, pathWithQuery)).openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = timeoutMs
            readTimeout = timeoutMs
            doInput = true
            setRequestProperty("Content-Type", "application/json; charset=utf-8")
            setRequestProperty("Accept", "application/json")
            setRequestProperty("X-Request-Id", requestId)
            setRequestProperty("X-Timestamp", timestamp)
            setRequestProperty("X-Nonce", nonce)
            setRequestProperty("X-Signature", signature)
            setRequestProperty("Idempotency-Key", requestId)
            setRequestProperty("X-App-Id", "android-demo")
        }
        if (method == "POST") {
            conn.doOutput = true
            conn.outputStream.use { it.write((body.ifEmpty { "{}" }).toByteArray(StandardCharsets.UTF_8)) }
        }

        val status = conn.responseCode
        val text = readAll(conn, status)
        val envelope = try {
            JSONObject(text)
        } catch (e: Exception) {
            throw ApiException(codeForStatus(status), "网关响应非 JSON（HTTP $status）", httpStatus = status, requestId = requestId)
        }
        val code = envelope.optString("code", "")
        if (code != "0") {
            val diag = envelope.optJSONObject("data")
            throw ApiException(
                code = code.ifBlank { codeForStatus(status) },
                message = envelope.optString("message", "请求失败"),
                channelCode = diag?.optString("channelCode")?.ifBlank { null },
                channelMessage = diag?.optString("channelMessage")?.ifBlank { null },
                httpStatus = status,
                requestId = envelope.optString("requestId").ifBlank { requestId }
            )
        }
        return envelope
    }

    private fun readAll(conn: HttpURLConnection, status: Int): String {
        val stream = if (status in 200..299) conn.inputStream else conn.errorStream
        if (stream == null) return ""
        return BufferedReader(InputStreamReader(stream, StandardCharsets.UTF_8)).use { it.readText() }
    }

    /** 拼接基地址与接口路径：基地址可能已带 /v1（如 https://host/v1），避免出现 /v1/v1。 */
    private fun joinUrl(base: String, path: String): String {
        val b = base.trimEnd('/')
        val p = if (path.startsWith("/")) path else "/$path"
        val normalizedBase = if (b.endsWith("/v1") && p.startsWith("/v1/")) b.removeSuffix("/v1") else b
        return normalizedBase + p
    }

    private fun codeForStatus(status: Int): String = when (status) {
        400 -> "10001"
        401, 403 -> "40001"
        429 -> "40003"
        in 500..599 -> "50001"
        else -> "50001"
    }

    private fun randomAlnum(size: Int): String {
        val chars = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789"
        val sb = StringBuilder(size)
        repeat(size) { sb.append(chars[(Math.random() * chars.length).toInt()]) }
        return sb.toString()
    }
}
