package com.copilotremote.core.network

import com.copilotremote.core.model.BootstrapResponse
import com.copilotremote.core.model.ChallengeRequest
import com.copilotremote.core.model.ChallengeResponse
import com.copilotremote.core.model.ChatMessage
import com.copilotremote.core.model.CreateProjectRequest
import com.copilotremote.core.model.CreateProjectResponse
import com.copilotremote.core.model.PairRequest
import com.copilotremote.core.model.PairResponse
import com.copilotremote.core.model.UpdateProjectsRootRequest
import com.copilotremote.core.model.UpdateProjectsRootResponse
import com.copilotremote.core.model.VerifyRequest
import com.copilotremote.core.model.VerifyResponse
import com.copilotremote.core.security.GatewayConfigStore
import com.copilotremote.core.security.HardwareIdentityManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.util.Locale
import java.util.concurrent.TimeUnit

class GatewayApiException(
    val statusCode: Int,
    override val message: String,
) : IOException(message)

class GatewayApiClient(
    private val identityManager: HardwareIdentityManager,
    private val configStore: GatewayConfigStore,
    val httpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .writeTimeout(25, TimeUnit.SECONDS)
        .pingInterval(20, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .build(),
) {
    val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        classDiscriminator = "type"
    }

    private val jsonMedia = "application/json; charset=utf-8".toMediaType()

    private fun isSpanish(): Boolean = Locale.getDefault().language.equals("es", ignoreCase = true)

    private fun validateUrl(raw: String): HttpUrl {
        val es = isSpanish()
        val base = GatewayConfigStore.normalizeBaseUrl(raw)
        require(base.isNotBlank()) {
            if (es) "Introduce la URL de tu túnel Cloudflare" else "Enter your Cloudflare Tunnel URL"
        }
        val parsed = base.toHttpUrlOrNull()
            ?: throw GatewayApiException(statusCode = 0, message = if (es) "URL inválida." else "Invalid URL.")
        val isHttps = parsed.scheme == "https"
        val isLocalDev = parsed.scheme == "http" &&
            parsed.host in setOf("127.0.0.1", "10.0.2.2", "localhost")
        if (!isHttps && !isLocalDev) {
            throw GatewayApiException(
                statusCode = 0,
                message = if (es) {
                    "Por seguridad, usa HTTPS (tu URL de Cloudflare Tunnel)."
                } else {
                    "For security, use HTTPS (your Cloudflare Tunnel URL)."
                },
            )
        }
        return parsed
    }

    private fun buildUrl(base: HttpUrl, vararg segments: String): HttpUrl {
        val b = base.newBuilder()
        segments.forEach { b.addPathSegment(it) }
        return b.build()
    }

    suspend fun pair(
        rawBaseUrl: String,
        pairingCode: String,
        deviceName: String,
    ): PairResponse = withContext(Dispatchers.IO) {
        val base = validateUrl(rawBaseUrl)
        val normalizedCode = pairingCode.trim().uppercase()
        val identity = identityManager.getOrCreateIdentity()
        val ts = System.currentTimeMillis() / 1000L
        val payload = "pair|$normalizedCode|${identity.deviceId}|$ts"
        val sigB64 = identityManager.signPayload(payload)

        val body = json.encodeToString(
            PairRequest(
                pairingCode = normalizedCode,
                deviceId = identity.deviceId,
                deviceName = deviceName.trim().ifBlank { "Android Phone" },
                publicKeySpkiB64 = identity.publicKeySpkiB64,
                timestamp = ts,
                signatureB64 = sigB64,
            ),
        )

        val req = Request.Builder()
            .url(buildUrl(base, "api", "v1", "auth", "pair"))
            .post(body.toRequestBody(jsonMedia))
            .build()

        execute(req) { raw ->
            val resp = json.decodeFromString<PairResponse>(raw)
            configStore.savePairing(base.toString().trimEnd('/'), deviceName)
            resp
        }
    }

    suspend fun ensureAuthenticated(): String = withContext(Dispatchers.IO) {
        val now = System.currentTimeMillis() / 1000L
        val existing = configStore.sessionToken
        if (!existing.isNullOrBlank() && configStore.sessionTokenExpiresAt > now + 60) {
            return@withContext existing
        }
        authenticate()
    }

    suspend fun authenticate(): String = withContext(Dispatchers.IO) {
        val base = validateUrl(configStore.load().baseUrl)
        val identity = identityManager.getOrCreateIdentity()

        val chBody = json.encodeToString(ChallengeRequest(deviceId = identity.deviceId))
        val chReq = Request.Builder()
            .url(buildUrl(base, "api", "v1", "auth", "challenge"))
            .post(chBody.toRequestBody(jsonMedia))
            .build()

        val challenge = execute(chReq) { raw ->
            json.decodeFromString<ChallengeResponse>(raw)
        }

        val ts = System.currentTimeMillis() / 1000L
        val payload = "auth|${challenge.nonceB64}|${identity.deviceId}|$ts"
        val sigB64 = identityManager.signPayload(payload)

        val verBody = json.encodeToString(
            VerifyRequest(
                deviceId = identity.deviceId,
                challengeId = challenge.challengeId,
                timestamp = ts,
                signatureB64 = sigB64,
            ),
        )
        val verReq = Request.Builder()
            .url(buildUrl(base, "api", "v1", "auth", "verify"))
            .post(verBody.toRequestBody(jsonMedia))
            .build()

        val verified = execute(verReq) { raw ->
            json.decodeFromString<VerifyResponse>(raw)
        }

        configStore.sessionToken = verified.accessToken
        configStore.sessionTokenExpiresAt = verified.expiresAt
        verified.accessToken
    }

    suspend fun fetchBootstrap(): BootstrapResponse = withContext(Dispatchers.IO) {
        val base = validateUrl(configStore.load().baseUrl)
        val token = ensureAuthenticated()
        val req = Request.Builder()
            .url(buildUrl(base, "api", "v1", "bootstrap"))
            .header("Authorization", "Bearer $token")
            .get()
            .build()
        executeWithReauth(req) { raw ->
            json.decodeFromString<BootstrapResponse>(raw)
        }
    }

    suspend fun fetchSessionHistory(sessionId: String): List<ChatMessage> = withContext(Dispatchers.IO) {
        val base = validateUrl(configStore.load().baseUrl)
        val token = ensureAuthenticated()
        val req = Request.Builder()
            .url(buildUrl(base, "api", "v1", "sessions", sessionId, "history"))
            .header("Authorization", "Bearer $token")
            .get()
            .build()
        executeWithReauth(req) { raw ->
            json.decodeFromString<List<ChatMessage>>(raw)
        }
    }

    suspend fun updateProjectsRoot(projectsRoot: String): UpdateProjectsRootResponse = withContext(Dispatchers.IO) {
        val base = validateUrl(configStore.load().baseUrl)
        val token = ensureAuthenticated()
        val body = json.encodeToString(UpdateProjectsRootRequest(projectsRoot = projectsRoot.trim()))
        val req = Request.Builder()
            .url(buildUrl(base, "api", "v1", "settings", "projects-root"))
            .header("Authorization", "Bearer $token")
            .put(body.toRequestBody(jsonMedia))
            .build()
        executeWithReauth(req) { raw ->
            json.decodeFromString<UpdateProjectsRootResponse>(raw)
        }
    }

    suspend fun deleteSession(sessionId: String) = withContext(Dispatchers.IO) {
        val base = validateUrl(configStore.load().baseUrl)
        val token = ensureAuthenticated()
        val req = Request.Builder()
            .url(buildUrl(base, "api", "v1", "sessions", sessionId))
            .header("Authorization", "Bearer $token")
            .delete()
            .build()
        executeWithReauth(req) { Unit }
    }

    suspend fun createProject(name: String): CreateProjectResponse = withContext(Dispatchers.IO) {
        val base = validateUrl(configStore.load().baseUrl)
        val token = ensureAuthenticated()
        val body = json.encodeToString(CreateProjectRequest(name = name.trim()))
        val req = Request.Builder()
            .url(buildUrl(base, "api", "v1", "projects"))
            .header("Authorization", "Bearer $token")
            .post(body.toRequestBody(jsonMedia))
            .build()
        executeWithReauth(req) { raw ->
            json.decodeFromString<CreateProjectResponse>(raw)
        }
    }

    private suspend fun <T> executeWithReauth(req: Request, parse: (String) -> T): T {
        return try {
            execute(req, parse)
        } catch (e: GatewayApiException) {
            if (e.statusCode == 403 || e.statusCode == 401) {
                configStore.clearSessionToken()
                val freshToken = authenticate()
                val retried = req.newBuilder()
                    .header("Authorization", "Bearer $freshToken")
                    .build()
                execute(retried, parse)
            } else {
                throw e
            }
        }
    }

    private fun <T> execute(req: Request, parse: (String) -> T): T {
        httpClient.newCall(req).execute().use { resp ->
            val raw = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                val es = isSpanish()
                val msg = when (resp.code) {
                    403 -> if (es) {
                        "Acceso denegado (403): dispositivo no autorizado o código inválido/caducado."
                    } else {
                        "Access denied (403): unauthorized device or invalid/expired code."
                    }
                    429 -> if (es) {
                        "Demasiados intentos (429): espera un minuto."
                    } else {
                        "Too many attempts (429): wait a minute."
                    }
                    else -> "HTTP ${resp.code}: ${raw.ifBlank { resp.message }}"
                }
                throw GatewayApiException(resp.code, msg)
            }
            return parse(raw)
        }
    }
}
