package com.tony.lightvw.data

import android.util.Base64
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.plugins.cookies.HttpCookies
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.parameter
import io.ktor.client.request.request
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.client.statement.request
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.contentType
import io.ktor.serialization.kotlinx.json.json
import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.UUID
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/**
 * Client for the North American myVW / Car-Net backend.
 *
 * The protocol is unofficial and follows the one used by python-vw-carnet 0.5.3
 * (MIT) plus the older Car-Net command documentation. Volkswagen has been
 * tightening sign-in: since around July 2026 the authorization-code exchange can
 * return HTTP 401 INVALID_REQUEST unless the official, Play-Integrity-attested
 * app performs it. When that happens this client surfaces AuthBlocked rather
 * than pretending the password was wrong.
 */
class VwApi {
    private val json = Json { ignoreUnknownKeys = true }
    private var spin: String = ""

    fun setSpin(value: String) {
        spin = value
    }

    private val client = HttpClient(OkHttp) {
        install(ContentNegotiation) { json(json) }
        install(HttpCookies)
        install(HttpTimeout) {
            requestTimeoutMillis = 45_000
            connectTimeoutMillis = 20_000
            socketTimeoutMillis = 45_000
        }
        expectSuccess = false
        followRedirects = false
    }

    suspend fun signIn(credentials: VwCredentials): LoginResult {
        val pkce = pkcePair()
        val state = UUID.randomUUID().toString()

        val start = getFollowing("$BASE_URL/oidc/v1/authorize") {
            parameter("client_id", CLIENT_ID)
            parameter("scope", "openid")
            parameter("response_type", "code")
            parameter("prompt", "login")
            parameter("redirect_uri", REDIRECT_URI)
            parameter("state", state)
            parameter("code_challenge", pkce.challenge)
            parameter("code_challenge_method", "S256")
            parameter("ui_locales", "en-US")
            header(HttpHeaders.UserAgent, WEB_USER_AGENT)
        }
        val startUrl = start.request.url.toString()

        val identifierForm = parseForm(start.bodyAsText(), "/login/identifier")
            ?: throw VwApiException(Kind.AuthFailed, "VW sign-in page changed; email form not found.")

        val identifierResponse = followRedirects(
            postForm(
                resolveUrl(startUrl, identifierForm.action),
                identifierForm.fields + mapOf("email" to credentials.email),
                referer = startUrl,
            ),
        )
        if (identifierResponse.status.value >= 400) {
            throw VwApiException(
                Kind.AuthFailed,
                "VW rejected the email step (HTTP ${identifierResponse.status.value}).",
            )
        }

        val passwordResponse = submitPassword(
            pageUrl = identifierResponse.request.url.toString(),
            html = identifierResponse.bodyAsText(),
            credentials = credentials,
        )

        val code = extractAuthorizationCode(passwordResponse)
            ?: throw VwApiException(
                Kind.AuthFailed,
                "VW did not return an authorization code. Check the email, password and that the account has myVW access.",
            )

        val tokens = exchangeCode(code, pkce.verifier)
        val garage = loadGarage(tokens)
        return LoginResult(
            tokens = tokens,
            userId = garage.userId,
            vwId = garage.vwId,
            vehicles = garage.vehicles,
        )
    }

    /**
     * Refreshes the access token. Returns null when the refresh token itself is
     * dead, so the caller can perform a full sign-in.
     */
    suspend fun refresh(tokens: VwTokens, userId: String): VwTokens? {
        if (!tokens.refreshValid()) return null
        val response = client.request("$BASE_URL/oidc/v1/token") {
            method = HttpMethod.Post
            contentType(ContentType.Application.FormUrlEncoded)
            header(HttpHeaders.UserAgent, APP_USER_AGENT)
            header("X-User-Id", userId)
            appHeaders()
            setBody(
                formBody(
                    mapOf(
                        "refresh_token" to tokens.refreshToken,
                        "client_id" to CLIENT_ID,
                        "grant_type" to "refresh_token",
                        "code_verifier" to randomHex(32),
                    ),
                ),
            )
        }
        if (response.status.value >= 400) return null
        return runCatching {
            val refreshed = parseTokens(response.bodyAsText())
            refreshed.copy(
                idToken = refreshed.idToken.ifBlank { tokens.idToken },
                refreshToken = refreshed.refreshToken.ifBlank { tokens.refreshToken },
                refreshExpiresAt = refreshed.refreshExpiresAt.takeIf { it > 0 } ?: tokens.refreshExpiresAt,
            )
        }.getOrNull()
    }

    suspend fun loadGarage(tokens: VwTokens): Garage {
        ensureAccess(tokens)
        val response = apiGet(
            "/account/v1/garage",
            tokens.accessToken,
            query = mapOf("idToken" to tokens.idToken),
        )
        val root = responseJson(response)
        val data = root.child("data") ?: throw VwApiException(Kind.Http, "VW returned no account data.")
        val user = data.child("user")
        val userId = user?.text("userId") ?: throw VwApiException(Kind.Http, "VW returned no user id.")
        val vwId = user.text("vwId").orEmpty()
        val vehicles = data.child("vehicles")?.jsonArray.orEmpty().mapNotNull { element ->
            val wrapper = element.jsonObject
            val vehicle = wrapper.child("vehicle") ?: wrapper
            val roles = wrapper.child("rolesAndRights")
            val vehicleId = vehicle.text("vehicleId") ?: return@mapNotNull null
            val modelName = vehicle.text("modelName").orEmpty()
            val modelDesc = vehicle.text("modelDesc").orEmpty()
            GarageVehicle(
                vehicleId = vehicleId,
                vin = vehicle.text("vin").orEmpty(),
                modelName = modelName,
                modelYear = vehicle.text("modelYear").orEmpty(),
                modelCode = vehicle.text("modelCode").orEmpty(),
                tsp = vehicle.text("tspProvider") ?: roles?.text("tsp").orEmpty(),
                tspAccountNumber = roles?.text("tspAccountNum")
                    ?: roles?.text("tspAccountNumber")
                    ?: vehicle.text("tspAccountNum").orEmpty(),
                electric = listOf(modelName, modelDesc).any {
                    it.contains("ID.", ignoreCase = true) ||
                        it.contains("e-Golf", ignoreCase = true) ||
                        it.contains("id_", ignoreCase = true)
                },
            )
        }
        return Garage(userId, vwId, vehicles)
    }

    suspend fun loadSnapshot(
        session: VwSession,
        vehicle: GarageVehicle,
        forceRefresh: Boolean = false,
    ): SnapshotResult {
        ensureAccess(session.tokens)
        val token = vehicleToken(session, vehicle, force = false) ?: session.tokens.accessToken

        if (forceRefresh) {
            runCatching { requestFreshStatus(session, vehicle) }
        }

        val statusResponse = apiGet("/rvs/v1/vehicle/${vehicle.vehicleId}", token)
        val statusRoot = responseJson(statusResponse)
        val status = statusRoot.child("data") ?: throw VwApiException(Kind.Http, "VW returned no vehicle status.")

        val ev = runCatching {
            val evResponse = apiGet(
                "/ev/v1/user/${session.userId}/vehicle/${vehicle.vehicleId}/summary",
                token,
                query = mapOf("tempUnit" to "f"),
            )
            responseJson(evResponse).child("data")
        }.getOrNull()

        return SnapshotResult(
            snapshot = mapSnapshot(vehicle, status, ev),
            updatedVehicleToken = currentVehicleToken(session),
        )
    }

    suspend fun execute(session: VwSession, vehicle: GarageVehicle, command: VwCommand) {
        ensureAccess(session.tokens)
        val tspToken = vehicleToken(session, vehicle, force = false)
            ?: throw VwApiException(Kind.AuthFailed, "VW needs a fresh S-PIN session for this command. Pull to refresh, then try again.")

        when (command) {
            VwCommand.Lock -> legacyCommand(session, vehicle, tspToken, HttpMethod.Put, "exterior/doors", mapOf("lock" to true))
            VwCommand.Unlock -> legacyCommand(session, vehicle, tspToken, HttpMethod.Put, "exterior/doors", mapOf("lock" to false))
            VwCommand.FlashLights -> legacyCommand(session, vehicle, tspToken, HttpMethod.Put, "exterior/horn_and_lights", mapOf("horn" to false, "lights" to true))
            VwCommand.Honk -> legacyCommand(session, vehicle, tspToken, HttpMethod.Put, "exterior/horn_and_lights", mapOf("horn" to true, "lights" to false))
            VwCommand.StartCharging -> legacyCommand(session, vehicle, tspToken, HttpMethod.Patch, "status/charging", mapOf("active" to true))
            VwCommand.StopCharging -> legacyCommand(session, vehicle, tspToken, HttpMethod.Patch, "status/charging", mapOf("active" to false))
            VwCommand.StartClimate -> climateCommand(session, vehicle, tspToken, start = true)
            VwCommand.StopClimate -> climateCommand(session, vehicle, tspToken, start = false)
        }
    }

    fun close() {
        client.close()
    }

    private suspend fun climateCommand(
        session: VwSession,
        vehicle: GarageVehicle,
        tspToken: String,
        start: Boolean,
    ) {
        // Modern EV route first; older vehicles fall back to the MPS climate route.
        val modern = client.request(
            "$BASE_URL/ev/v1/vehicle/${vehicle.vehicleId}/pretripclimate/${if (start) "start" else "stop"}",
        ) {
            method = HttpMethod.Post
            header(HttpHeaders.Authorization, "Bearer $tspToken")
            appHeaders()
            setBody("")
        }
        if (modern.status.value in 200..299) return
        legacyCommand(
            session,
            vehicle,
            tspToken,
            HttpMethod.Put,
            "status/climate",
            mapOf("active" to start),
        )
    }

    private suspend fun legacyCommand(
        session: VwSession,
        vehicle: GarageVehicle,
        tspToken: String,
        method: HttpMethod,
        path: String,
        fields: Map<String, Any>,
    ) {
        val account = vehicle.tspAccountNumber.ifBlank { vehicle.vehicleId }
        val body = buildJsonObject {
            put("tsp_token", tspToken)
            put("email", session.email)
            put("vw_id", session.vwId)
            fields.forEach { (key, value) ->
                when (value) {
                    is Boolean -> put(key, value)
                    is Int -> put(key, value)
                    else -> put(key, value.toString())
                }
            }
        }
        val response = client.request("$BASE_URL/mps/v1/vehicles/$account/$path") {
            this.method = method
            header(HttpHeaders.Authorization, "Bearer ${session.tokens.accessToken}")
            header("X-User-Id", session.userId)
            header("X-User-Agent", "mobile-android")
            header("X-App-Uuid", stableAppUuid(session.userId))
            header("X-App-Version", APP_VERSION)
            contentType(ContentType.Application.Json)
            setBody(body.toString())
        }
        if (response.status.value !in 200..299) {
            val detail = response.bodyAsText().take(300)
            throw VwApiException(
                Kind.CommandFailed,
                "VW refused the command (HTTP ${response.status.value}). $detail",
            )
        }
    }

    private suspend fun requestFreshStatus(session: VwSession, vehicle: GarageVehicle) {
        val tspToken = vehicleToken(session, vehicle, force = false) ?: return
        val account = vehicle.tspAccountNumber.ifBlank { vehicle.vehicleId }
        val body = buildJsonObject {
            put("tsp_token", tspToken)
            put("email", session.email)
            put("vw_id", session.vwId)
        }
        val response = client.request("$BASE_URL/mps/v1/vehicles/$account/status/fresh") {
            method = HttpMethod.Put
            header(HttpHeaders.Authorization, "Bearer ${session.tokens.accessToken}")
            header("X-User-Id", session.userId)
            header("X-User-Agent", "mobile-android")
            header("X-App-Uuid", stableAppUuid(session.userId))
            contentType(ContentType.Application.Json)
            setBody(body.toString())
        }
        if (response.status.value !in 200..299) {
            throw VwApiException(Kind.CommandFailed, "VW refused the status refresh.")
        }
    }

    private suspend fun vehicleToken(
        session: VwSession,
        vehicle: GarageVehicle,
        force: Boolean,
    ): String? {
        val now = nowSeconds()
        if (!force &&
            session.vehicleTokenVehicleId == vehicle.vehicleId &&
            session.vehicleToken.isNotBlank() &&
            session.vehicleTokenExpiresAt > now + 60
        ) {
            return session.vehicleToken
        }
        if (session.userId.isBlank() || vehicle.tsp.isBlank() || session.tokens.idToken.isBlank()) {
            return null
        }

        val challengeResponse = apiGet("/ss/v1/user/${session.userId}/challenge", session.tokens.accessToken)
        val challenge = responseJson(challengeResponse).child("data")?.text("challenge") ?: return null

        if (spin.isBlank()) return null
        val spinHash = sha512Hex("$challenge.$spin")

        val request = buildJsonObject {
            put("idToken", session.tokens.idToken)
            put("tsp", vehicle.tsp)
            put("spinHash", spinHash)
        }
        val response = client.request("$BASE_URL/ss/v1/user/${session.userId}/vehicle/${vehicle.vehicleId}/session") {
            method = HttpMethod.Post
            header(HttpHeaders.Authorization, "Bearer ${session.tokens.accessToken}")
            appHeaders()
            contentType(ContentType.Application.Json)
            setBody(request.toString())
        }
        if (response.status.value !in 200..299) return null
        val token = responseJson(response).child("data")?.text("carnetVehicleToken") ?: return null
        session.vehicleToken = token
        session.vehicleTokenVehicleId = vehicle.vehicleId
        session.vehicleTokenExpiresAt = jwtExpiry(token) ?: (now + 45 * 60)
        return token
    }

    private fun currentVehicleToken(session: VwSession): Pair<String, Long>? =
        session.vehicleToken.takeIf { it.isNotBlank() }?.let { it to session.vehicleTokenExpiresAt }

    private suspend fun exchangeCode(code: String, verifier: String): VwTokens {
        val response = postForm(
            "$BASE_URL/oidc/v1/token",
            mapOf(
                "code" to code,
                "client_id" to CLIENT_ID,
                "redirect_uri" to REDIRECT_URI,
                "code_verifier" to verifier,
                "grant_type" to "authorization_code",
            ),
            appHeaders = true,
        )
        val text = response.bodyAsText()
        if (response.status.value >= 400) {
            val errorCode = runCatching {
                json.parseToJsonElement(text).jsonObject
                    .child("error")?.text("errorCode")
            }.getOrNull()
            val blocked = response.status.value == 401 || errorCode == "INVALID_REQUEST"
            throw VwApiException(
                if (blocked) Kind.AuthBlocked else Kind.AuthFailed,
                if (blocked) {
                    "VW's token endpoint rejected this sign-in (${errorCode ?: "HTTP ${response.status.value}"}). " +
                        "VW now requires its official, attested app for this step, so third-party sign-in is blocked. " +
                        "Your password was accepted; this is a server-side restriction."
                } else {
                    "VW token exchange failed (HTTP ${response.status.value})."
                },
            )
        }
        return parseTokens(text)
    }

    private fun parseTokens(text: String): VwTokens {
        val obj = json.parseToJsonElement(text).jsonObject
        val now = nowSeconds()
        return VwTokens(
            accessToken = obj.text("access_token").orEmpty(),
            idToken = obj.text("id_token").orEmpty(),
            refreshToken = obj.text("refresh_token").orEmpty(),
            accessExpiresAt = now + (obj.long("expires_in") ?: 1800L),
            idExpiresAt = now + (obj.long("id_expires_in") ?: 1800L),
            refreshExpiresAt = now + (obj.long("refresh_expires_in") ?: 0L),
        )
    }

    private suspend fun submitPassword(
        pageUrl: String,
        html: String,
        credentials: VwCredentials,
    ): HttpResponse {
        val form = parseForm(html, "/login/authenticate")
        val action: String
        val fields: MutableMap<String, String>
        if (form != null) {
            action = resolveUrl(pageUrl, form.action)
            fields = form.fields.toMutableMap()
        } else {
            val csrf = regexValue(html, """csrf_token\s*:\s*['"]([^'"]+)['"]""")
                ?: throw VwApiException(Kind.AuthFailed, "VW sign-in page changed; CSRF token not found.")
            val relay = regexValue(html, """"relayState"\s*:\s*"([^"]+)"""")
                ?: throw VwApiException(Kind.AuthFailed, "VW sign-in page changed; relay state not found.")
            val hmac = regexValue(html, """"hmac"\s*:\s*"([^"]+)"""")
                ?: throw VwApiException(Kind.AuthFailed, "VW sign-in page changed; HMAC not found.")
            val email = regexValue(html, """"email"\s*:\s*"([^"]+)"""") ?: credentials.email
            val postAction = regexValue(html, """"postAction"\s*:\s*"([^"]+)"""")
                ?: throw VwApiException(Kind.AuthFailed, "VW sign-in page changed; password action not found.")
            action = resolveUrl(pageUrl, postAction)
            fields = mutableMapOf(
                "_csrf" to csrf,
                "relayState" to relay,
                "email" to email,
                "hmac" to hmac,
            )
        }
        fields["email"] = credentials.email
        fields["password"] = credentials.password

        return postForm(action, fields, referer = pageUrl)
    }

    private suspend fun extractAuthorizationCode(response: HttpResponse): String? {
        var current = response
        var hops = 0
        while (hops < 12) {
            val location = current.headers[HttpHeaders.Location]
            if (location != null) {
                if (location.startsWith(REDIRECT_URI)) return queryParam(location, "code")
                val nextUrl = resolveUrl(current.request.url.toString(), location)
                if (nextUrl.startsWith(REDIRECT_URI)) return queryParam(nextUrl, "code")
                current = client.get(nextUrl) {
                    header(HttpHeaders.UserAgent, WEB_USER_AGENT)
                    header("X-Requested-With", "com.vw.carnet.release")
                }
                hops++
                continue
            }
            val body = current.bodyAsText()
            regexValue(body, """[?&]code=([A-Za-z0-9._~-]+)""")?.let { return it }
            return null
        }
        return null
    }

    private suspend fun apiGet(
        path: String,
        token: String,
        query: Map<String, String> = emptyMap(),
    ): HttpResponse {
        val response = client.get("$BASE_URL$path") {
            header(HttpHeaders.Authorization, "Bearer $token")
            header(HttpHeaders.UserAgent, APP_USER_AGENT)
            appHeaders()
            query.forEach { (key, value) -> parameter(key, value) }
        }
        return response
    }

    private suspend fun responseJson(response: HttpResponse): JsonObject {
        val text = response.bodyAsText()
        if (response.status.value !in 200..299) {
            throw VwApiException(
                Kind.Http,
                "VW request failed (HTTP ${response.status.value}). ${text.take(240)}",
            )
        }
        return runCatching { json.parseToJsonElement(text).jsonObject }
            .getOrElse { throw VwApiException(Kind.Http, "VW returned an unreadable response.") }
    }

    private suspend fun postForm(
        url: String,
        values: Map<String, String>,
        referer: String? = null,
        appHeaders: Boolean = false,
    ): HttpResponse = client.request(url) {
        method = HttpMethod.Post
        contentType(ContentType.Application.FormUrlEncoded)
        header(HttpHeaders.UserAgent, if (appHeaders) APP_USER_AGENT else WEB_USER_AGENT)
        header("X-Requested-With", "com.vw.carnet.release")
        if (referer != null) {
            header("Referer", referer)
            header(HttpHeaders.Origin, IDENTITY_URL)
        }
        if (appHeaders) appHeaders()
        setBody(formBody(values))
    }

    private suspend fun getFollowing(
        url: String,
        block: io.ktor.client.request.HttpRequestBuilder.() -> Unit,
    ): HttpResponse {
        var current = client.get(url) { block() }
        var hops = 0
        while (current.status.value in 300..399 && hops < 12) {
            val location = current.headers[HttpHeaders.Location] ?: break
            current = client.get(resolveUrl(current.request.url.toString(), location)) {
                header(HttpHeaders.UserAgent, WEB_USER_AGENT)
                header("X-Requested-With", "com.vw.carnet.release")
            }
            hops++
        }
        return current
    }

    private suspend fun followRedirects(response: HttpResponse): HttpResponse {
        var current = response
        var hops = 0
        while (current.status.value in 300..399 && hops < 12) {
            val location = current.headers[HttpHeaders.Location] ?: break
            if (location.startsWith(REDIRECT_URI)) return current
            current = client.get(resolveUrl(current.request.url.toString(), location)) {
                header(HttpHeaders.UserAgent, WEB_USER_AGENT)
                header("X-Requested-With", "com.vw.carnet.release")
            }
            hops++
        }
        return current
    }

    private fun io.ktor.client.request.HttpRequestBuilder.appHeaders() {
        header("X-User-Agent", "mobile-android")
        header("X-Mobile-Session-Id", stableAppUuid("mobile-session"))
        header("X-App-Uuid", stableAppUuid("app"))
        header("X-User-Locale", "en-US")
        header("X-User-Country", "US")
        header("X-App-Version", APP_VERSION)
        header("X-App-Device-Model", DEVICE_MODEL)
        header("X-App-Device-Os", "34")
    }

    private fun ensureAccess(tokens: VwTokens) {
        if (!tokens.accessValid()) {
            throw VwApiException(Kind.AuthFailed, "VW session expired. Sign in again.")
        }
    }

    private fun mapSnapshot(
        vehicle: GarageVehicle,
        status: JsonObject,
        ev: JsonObject?,
    ): VehicleSnapshot {
        val exterior = status.child("exteriorStatus")
        val locks = exterior?.child("doorLockStatus")
        val lockState = when {
            status.text("lockStatus").equals("LOCKED", true) -> LockState.Locked
            status.text("lockStatus").equals("UNLOCKED", true) -> LockState.Unlocked
            locks == null -> LockState.Unknown
            else -> {
                val values = locks.values.mapNotNull { value ->
                    runCatching { value.jsonPrimitive.content }.getOrNull()
                        ?.takeIf { it.equals("LOCKED", true) || it.equals("UNLOCKED", true) }
                }
                when {
                    values.all { it.equals("LOCKED", true) } -> LockState.Locked
                    values.all { it.equals("UNLOCKED", true) } -> LockState.Unlocked
                    values.isEmpty() -> LockState.Unknown
                    else -> LockState.Partial
                }
            }
        }

        val doors = exterior?.child("doorStatus")?.openLabels("door") ?: emptyList()
        val windows = exterior?.child("windowStatus")?.openLabels("window") ?: emptyList()
        val power = status.child("powerStatus")
        val legacyBattery = power?.child("battery")

        val soc = ev?.child("batteryAndPlugStatus")?.child("batteryStatus")?.int("currentSOCPct")
            ?: legacyBattery?.int("chargePercentRemaining")
            ?: power?.int("fuelPercentRemaining")?.takeIf { vehicle.electric }

        val evRange = ev?.child("batteryAndPlugStatus")?.child("batteryStatus")
            ?.child("cruisingRange")?.int("range")
        val range = evRange ?: power?.int("cruiseRange")
        val rangeUnit = power?.text("cruiseRangeUnits")?.let { if (it.startsWith("MI", true)) "MI" else "KM" } ?: "MI"

        val plugState = ev?.child("batteryAndPlugStatus")?.child("plugStatus")?.text("plugConnectionState")
            ?: legacyBattery?.text("chargePlug")
        val chargingState = ev?.child("batteryAndPlugStatus")?.child("chargingStatus")?.text("currentChargeState")
        val charging = chargingState?.contains("CHARG", true) == true ||
            plugState?.contains("CHARG", true) == true

        val climateReport = ev?.child("climateStatus")?.child("climateStatusReport")
        val climateSettings = ev?.child("climateStatus")?.child("climateSettings")
        val climateOn = climateReport?.text("climateStatusInd")?.let {
            it.equals("ON", true) || it.contains("ACTIVE", true)
        } ?: false
        val targetTemp = climateSettings?.child("targetTemperature")?.let {
            val value = it.int("temperature")
            val unit = it.text("unit").orEmpty()
            if (value == null) null else "$value°$unit"
        }

        val location = status.child("location") ?: status.child("lastParkedLocation")
        val locationAt = status.child("lastParkedLocation")?.long("timestamp")

        return VehicleSnapshot(
            vehicleId = vehicle.vehicleId,
            name = vehicle.displayName,
            lockState = lockState,
            batteryPercent = soc,
            fuelPercent = power?.int("fuelPercentRemaining")?.takeUnless { vehicle.electric },
            range = range,
            rangeUnit = rangeUnit,
            charging = charging,
            pluggedIn = plugState?.contains("CONNECT", true) == true || plugState?.contains("PLUG", true) == true,
            chargeTargetPercent = ev?.child("batteryAndPlugStatus")?.child("chargeSettings")?.int("targetSOCPercentage"),
            climateOn = climateOn,
            climateTarget = targetTemp,
            odometer = status.int("currentMileage"),
            odometerUnit = rangeUnit,
            openDoors = doors,
            openWindows = windows,
            latitude = location?.double("latitude"),
            longitude = location?.double("longitude"),
            capturedAtMs = status.long("timestamp")?.normalizeTimestamp(),
            locationAtMs = locationAt?.normalizeTimestamp(),
            electric = vehicle.electric,
        )
    }

    private fun JsonObject.openLabels(suffix: String): List<String> = entries.mapNotNull { (key, value) ->
        val state = runCatching { value.jsonPrimitive.content }.getOrNull() ?: return@mapNotNull null
        if (state.equals("OPEN", true) || state.equals("AJAR", true)) key.toLabel(suffix) else null
    }

    private fun String.toLabel(suffix: String): String {
        val spaced = replace(Regex("([a-z])([A-Z])"), "$1 $2").lowercase()
        return "$spaced $suffix"
    }

    private fun parseForm(html: String, actionContains: String): HtmlForm? {
        for (match in FORM_REGEX.findAll(html)) {
            val attrs = parseAttributes(match.groupValues[1])
            val action = attrs["action"] ?: continue
            if (!action.contains(actionContains, ignoreCase = true)) continue
            val fields = mutableMapOf<String, String>()
            for (input in INPUT_REGEX.findAll(match.groupValues[2])) {
                val inputAttrs = parseAttributes(input.groupValues[1])
                val name = inputAttrs["name"] ?: continue
                fields[name] = inputAttrs["value"].orEmpty()
            }
            return HtmlForm(action, fields)
        }
        return null
    }

    private fun parseAttributes(raw: String): Map<String, String> =
        ATTR_REGEX.findAll(raw).associate { it.groupValues[1].lowercase() to it.groupValues[2] }

    private fun resolveUrl(base: String, target: String): String {
        if (target.startsWith("http://") || target.startsWith("https://")) return target
        if (target.startsWith("//")) return "https:$target"
        return runCatching { URI(base).resolve(target).toString() }.getOrDefault(target)
    }

    private fun queryParam(url: String, name: String): String? {
        val query = runCatching { URI(url).rawQuery }.getOrNull() ?: return null
        return query.split("&").firstNotNullOfOrNull { part ->
            val pieces = part.split("=", limit = 2)
            if (pieces.size == 2 && pieces[0] == name) {
                URLDecoder.decode(pieces[1], "UTF-8")
            } else {
                null
            }
        }
    }

    private fun regexValue(text: String, pattern: String): String? =
        Regex(pattern, setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
            .find(text)?.groupValues?.getOrNull(1)

    private fun formBody(values: Map<String, String>): String =
        values.entries.joinToString("&") {
            "${URLEncoder.encode(it.key, "UTF-8")}=${URLEncoder.encode(it.value, "UTF-8")}"
        }

    private fun randomHex(bytes: Int): String {
        val buffer = ByteArray(bytes)
        SecureRandom().nextBytes(buffer)
        return buffer.joinToString("") { "%02x".format(it) }
    }

    private fun pkcePair(): PkcePair {
        val verifier = randomHex(32)
        val digest = MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray(Charsets.UTF_8))
        val challenge = Base64.encodeToString(
            digest,
            Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP,
        )
        return PkcePair(verifier, challenge)
    }

    private fun sha512Hex(value: String): String =
        MessageDigest.getInstance("SHA-512").digest(value.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }

    private fun jwtExpiry(token: String): Long? = runCatching {
        val payload = token.split(".")[1]
        val decoded = Base64.decode(payload, Base64.URL_SAFE or Base64.NO_WRAP)
        json.parseToJsonElement(String(decoded, Charsets.UTF_8)).jsonObject.long("exp")
    }.getOrNull()

    private fun stableAppUuid(seed: String): String =
        UUID.nameUUIDFromBytes("lightvw-$seed".toByteArray(Charsets.UTF_8)).toString()

    data class LoginResult(
        val tokens: VwTokens,
        val userId: String,
        val vwId: String,
        val vehicles: List<GarageVehicle>,
    )

    data class Garage(
        val userId: String,
        val vwId: String,
        val vehicles: List<GarageVehicle>,
    )

    data class SnapshotResult(
        val snapshot: VehicleSnapshot,
        val updatedVehicleToken: Pair<String, Long>?,
    )

    private data class HtmlForm(val action: String, val fields: Map<String, String>)
    private data class PkcePair(val verifier: String, val challenge: String)

    enum class Kind { AuthFailed, AuthBlocked, Http, CommandFailed }

    class VwApiException(val kind: Kind, message: String) : Exception(message)

    private companion object {
        const val BASE_URL = "https://b-h-s.spr.us00.p.con-veh.net"
        const val IDENTITY_URL = "https://identity.na.vwgroup.io"
        const val CLIENT_ID = "59992128-69a9-42c3-8621-7942041ba824_MYVW_ANDROID"
        const val REDIRECT_URI = "kombi:///login"
        const val APP_VERSION = "2026.3.11-8768"
        const val DEVICE_MODEL = "SM-G975U"
        const val APP_USER_AGENT = "okhttp/5.3.2"
        const val WEB_USER_AGENT =
            "Mozilla/5.0 (Linux; Android 11; SM-G975U Build/RP1A.200720.012; wv) " +
                "AppleWebKit/537.36 (KHTML, like Gecko) Version/4.0 " +
                "Chrome/83.0.4103.106 Mobile Safari/537.36"

        val FORM_REGEX = Regex("""<form\b([^>]*)>(.*?)</form>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
        val INPUT_REGEX = Regex("""<input\b([^>]*)>""", RegexOption.IGNORE_CASE)
        val ATTR_REGEX = Regex("""([A-Za-z_:][\w:.-]*)\s*=\s*["']([^"']*)["']""")
    }
}

internal fun GarageVehicle.sizeLabel(): String = if (modelYear.isNotBlank()) "$modelYear $modelName".trim() else modelName

internal fun JsonObject.child(name: String): JsonObject? = (this[name] as? JsonObject)

internal fun JsonObject.text(name: String): String? =
    (this[name] as? kotlinx.serialization.json.JsonPrimitive)?.let {
        if (it.isString) it.content else it.content.takeUnless { value -> value == "null" }
    }

internal fun JsonObject.int(name: String): Int? =
    (this[name] as? kotlinx.serialization.json.JsonPrimitive)?.content?.toDoubleOrNull()?.toInt()

internal fun JsonObject.long(name: String): Long? =
    (this[name] as? kotlinx.serialization.json.JsonPrimitive)?.content?.toDoubleOrNull()?.toLong()

internal fun JsonObject.double(name: String): Double? =
    (this[name] as? kotlinx.serialization.json.JsonPrimitive)?.content?.toDoubleOrNull()

private fun Long.normalizeTimestamp(): Long = if (this < 10_000_000_000L) this * 1000L else this

enum class VwCommand {
    Lock,
    Unlock,
    FlashLights,
    Honk,
    StartCharging,
    StopCharging,
    StartClimate,
    StopClimate,
}
