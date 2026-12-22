package com.allen.televault.telegram.client

import android.content.Context
import android.os.Build
import com.allen.televault.BuildConfig
import com.allen.televault.core.security.DatabaseKeyStore
import com.allen.televault.core.security.TelegramApiCredentialsStore
import com.allen.televault.domain.model.*
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import org.drinkless.tdlib.JsonClient
import org.json.JSONObject
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton

fun td(type: String, vararg fields: Pair<String, Any?>) = JSONObject().put("@type", type).apply { fields.forEach { (key, value) -> put(key, value ?: JSONObject.NULL) } }

class TelegramException(val code: Int, retryAfterSeconds: Long? = null, resourceMissing: Boolean = code == 404) : CloudOperationException(when {
    code == 429 -> "Telegram asked us to wait${retryAfterSeconds?.let { " $it seconds" } ?: ""}. Please retry later."
    code == 401 -> "Your Telegram session has expired. Please connect again."
    code == 400 -> "Telegram could not accept this request. Check your input and try again."
    code == 403 -> "Telegram denied access. Check that you own the private storage channel."
    else -> "Telegram could not finish this request. Please try again."
}, transient = code == 429 || code >= 500, retryAfterSeconds = retryAfterSeconds, rateLimited = code == 429, resourceMissing = resourceMissing)

@Singleton
class TdJsonClient @Inject constructor(@param:ApplicationContext private val context: Context, private val keys: DatabaseKeyStore,
    private val apiCredentials: TelegramApiCredentialsStore) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val requests = ConcurrentHashMap<String, CompletableDeferred<JSONObject>>()
    private val sequence = AtomicLong()
    private val mutableAuth = MutableStateFlow(AuthState())
    val auth = mutableAuth.asStateFlow()
    private val mutableAccountInfo = MutableStateFlow<AccountInfo?>(null)
    val accountInfo = mutableAccountInfo.asStateFlow()
    @Volatile private var profilePhotoFileId: Int = 0
    @Volatile private var clientId = 0
    @Volatile private var credentials: TelegramApiCredentialsStore.Credentials? = null
    private var receiveJob: Job? = null
    private val initializing = AtomicBoolean(false)
    val files = ConcurrentHashMap<Int, JSONObject>()
    val sentMessages = ConcurrentHashMap<String, JSONObject>()
    val sendErrors = ConcurrentHashMap<String, TelegramException>()
    val outgoingStorageChats: MutableSet<Long> = ConcurrentHashMap.newKeySet()
    val trackedFiles: MutableSet<Int> = ConcurrentHashMap.newKeySet()

    // Keystore, preferences and the native linker can block for hundreds of milliseconds.
    // Both Application startup and the Connect button call this from Main. Serialize the
    // actual initialization on IO; a second request observes the already-created client.
    fun start() { scope.launch { startClient() } }

    @Synchronized private fun startClient() {
        if (clientId != 0) return
        credentials = runCatching { apiCredentials.load() }.getOrNull()
        if (credentials == null) {
            mutableAuth.value = AuthState(AuthStep.SETUP_REQUIRED, "Add your Telegram API ID and hash in Settings to connect. Credentials are encrypted on this device and are not included in the app download.")
            return
        }
        try {
            System.loadLibrary("tdjsonjava")
            JsonClient.execute(td("setLogStream", "log_stream" to td("logStreamEmpty")).toString())
            JsonClient.execute(td("setLogVerbosityLevel", "new_verbosity_level" to 0).toString())
            clientId = JsonClient.createClientId()
            mutableAuth.value = AuthState()
            receiveJob = scope.launch {
                while (isActive) {
                    val raw = JsonClient.receive(1.0) ?: continue
                    val response = JSONObject(raw)
                    if (response.optInt("@client_id", clientId) != clientId) continue
                    response.optString("@extra").takeIf { it.isNotEmpty() }?.let { requests.remove(it)?.complete(response) }
                    handleUpdate(response)
                }
            }
            scope.launch { runCatching { request(td("getAuthorizationState")) }.onSuccess { authorization(it) }.onFailure { setupFailure() } }
        } catch (_: UnsatisfiedLinkError) {
            mutableAuth.value = AuthState(AuthStep.SETUP_REQUIRED, "The official TDLib native library is not installed for this device. Build the pinned TDLib JSONJava interface and add libtdjsonjava.so under app/src/main/jniLibs/<ABI>/. See README.md.")
        }
    }

    suspend fun request(value: JSONObject, timeoutMillis: Long = 60_000): JSONObject {
        check(clientId != 0) { "Telegram is not initialized. Open Settings to connect." }
        val targetClientId = clientId
        val id = sequence.incrementAndGet().toString()
        val result = CompletableDeferred<JSONObject>()
        requests[id] = result
        try {
            val payload = value.put("@extra", id).toString()
            // JsonClient.send enters native TDLib code. Keep even the synchronous enqueue off
            // the caller (often Main), so a slow native call cannot freeze an auth action.
            scope.launch {
                try { JsonClient.send(targetClientId, payload) }
                catch (error: Exception) { requests.remove(id)?.completeExceptionally(error) }
                catch (error: LinkageError) { requests.remove(id)?.completeExceptionally(error) }
            }
            val response = withTimeout(timeoutMillis) { result.await() }
            if (response.optString("@type") == "error") throw error(response)
            return response
        } finally { requests.remove(id) }
    }

    private fun error(value: JSONObject): TelegramException {
        val message = value.optString("message")
        val wait = Regex("(?:FLOOD_WAIT_|retry after )(\\d+)").find(message)?.groupValues?.get(1)?.toLongOrNull()
        val missingMessage = value.optInt("code") == 404 ||
            message.contains("message not found", ignoreCase = true) ||
            message.contains("message to delete not found", ignoreCase = true) ||
            message.contains("message_id_invalid", ignoreCase = true)
        return TelegramException(value.optInt("code"), wait, resourceMissing = missingMessage)
    }

    private suspend fun handleUpdate(value: JSONObject) {
        when (value.optString("@type")) {
            "updateAuthorizationState" -> authorization(value.getJSONObject("authorization_state"))
            "updateFile" -> {
                val file = value.getJSONObject("file")
                val id = file.getInt("id")
                if (id in trackedFiles) files[id] = file
                if (id == profilePhotoFileId) {
                    val local = file.optJSONObject("local")
                    if (local?.optBoolean("is_downloading_completed") == true) {
                        val path = local.optString("path")
                        if (path.isNotEmpty() && File(path).exists()) {
                            mutableAccountInfo.value = mutableAccountInfo.value?.copy(profilePhotoPath = path)
                        }
                    }
                }
            }
            "updateUser" -> {
                val user = value.getJSONObject("user")
                if (user.optLong("id") == auth.value.accountId) {
                    updateAccountFromUser(user)
                }
            }
            "updateMessageSendSucceeded" -> {
                val message = value.getJSONObject("message")
                if (message.getLong("chat_id") in outgoingStorageChats) sentMessages["${message.getLong("chat_id")}:${value.getLong("old_message_id")}"] = message
            }
            "updateMessageSendFailed" -> {
                val message = value.getJSONObject("message")
                if (message.getLong("chat_id") in outgoingStorageChats) sendErrors["${message.getLong("chat_id")}:${value.getLong("old_message_id")}"] = error(value.getJSONObject("error"))
            }
        }
    }

    private fun updateAccountFromUser(user: JSONObject) {
        val accountId = user.optLong("id")
        val firstName = user.optString("first_name").trim()
        val lastName = user.optString("last_name").trim()
        val displayName = listOf(firstName, lastName).filter { it.isNotBlank() }.joinToString(" ")
            .ifBlank { firstName.ifBlank { "Telegram User" } }
        val username = user.optJSONObject("usernames")?.optJSONArray("active_usernames")?.optString(0)?.takeIf { it.isNotBlank() }
            ?: user.optString("username").takeIf { it.isNotBlank() }
        val rawPhone = user.optString("phone_number").trim()
        val phoneNumber = if (rawPhone.isNotBlank()) {
            if (rawPhone.startsWith("+")) rawPhone else "+$rawPhone"
        } else null

        var photoPath: String? = null
        val profilePhoto = user.optJSONObject("profile_photo")
        val small = profilePhoto?.optJSONObject("small")
        if (small != null) {
            val fileId = small.optInt("id")
            val local = small.optJSONObject("local")
            val path = local?.optString("path").orEmpty()
            val completed = local?.optBoolean("is_downloading_completed") == true
            if (completed && path.isNotEmpty() && File(path).exists()) {
                photoPath = path
            } else if (fileId != 0) {
                profilePhotoFileId = fileId
                trackedFiles.add(fileId)
                scope.launch {
                    runCatching {
                        request(td("downloadFile", "file_id" to fileId, "priority" to 32, "offset" to 0, "limit" to 0, "synchronous" to false))
                    }
                }
            }
        }
        mutableAccountInfo.value = AccountInfo(
            accountId = accountId,
            firstName = firstName,
            lastName = lastName,
            displayName = displayName,
            username = username,
            phoneNumber = phoneNumber,
            profilePhotoPath = photoPath ?: mutableAccountInfo.value?.takeIf { it.accountId == accountId }?.profilePhotoPath,
        )
    }

    private fun authorization(state: JSONObject) {
        val type = state.getString("@type")
        val step = AuthorizationMapper.step(type)
        if (step == AuthStep.STARTING && initializing.get()) return
        if (step == AuthStep.READY && mutableAuth.value.step == AuthStep.READY) return
        val detail = when (step) {
            AuthStep.STARTING -> "Preparing your private session"
            AuthStep.PHONE -> "Enter your number with country code, for example +91…"
            AuthStep.CODE -> when (state.optJSONObject("code_info")?.optJSONObject("type")?.optString("@type")) {
                "authenticationCodeTypeTelegramMessage" -> "Check Telegram on your other device for the verification code."
                "authenticationCodeTypeSms" -> "Enter the code Telegram sent by SMS."
                else -> "Enter the verification code delivered by Telegram. Third-party apps may not receive SMS codes."
            }
            AuthStep.PASSWORD -> "Enter your Telegram two-step verification password."
            AuthStep.EMAIL -> "Telegram requires an email address for authentication."
            AuthStep.EMAIL_CODE -> "Enter the code Telegram sent to your email address."
            AuthStep.READY -> "Connected to Telegram"
            AuthStep.CLOSING -> "Closing your session"
            AuthStep.CLOSED -> "Session closed. Connect again when you are ready."
            else -> "This account requires an authorization step not supported in Phase 1 ($type). Complete account setup in the official Telegram app, then reconnect."
        }
        mutableAuth.value = AuthState(step, detail)
        if (step == AuthStep.STARTING && initializing.compareAndSet(false, true)) scope.launch {
            try {
                val version = request(td("getOption", "name" to "version")).optString("value")
                val commit = request(td("getOption", "name" to "commit_hash")).optString("value")
                require(version == BuildConfig.TDLIB_VERSION && commit == BuildConfig.TDLIB_COMMIT) { "TDLib version mismatch" }
                request(td("setTdlibParameters", "use_test_dc" to false,
                    "database_directory" to File(context.noBackupFilesDir, "telegram/database").apply { mkdirs() }.path,
                    "files_directory" to File(context.noBackupFilesDir, "telegram/files").apply { mkdirs() }.path,
                    "database_encryption_key" to keys.key(), "use_file_database" to true,
                    "use_chat_info_database" to true, "use_message_database" to true, "use_secret_chats" to false,
                    "api_id" to (credentials ?: error("Telegram API credentials are unavailable.")).apiId,
                    "api_hash" to (credentials ?: error("Telegram API credentials are unavailable.")).apiHash,
                    "system_language_code" to "en", "device_model" to Build.MODEL,
                    "system_version" to Build.VERSION.RELEASE, "application_version" to BuildConfig.VERSION_NAME))
            } catch (_: Exception) { setupFailure() }
        }
        if (step == AuthStep.READY) scope.launch {
            try {
                val me = request(td("getMe"))
                if (mutableAuth.value.step == AuthStep.READY) {
                    val accountId = me.getLong("id")
                    val firstName = me.optString("first_name").trim()
                    val lastName = me.optString("last_name").trim()
                    val displayName = listOf(firstName, lastName).filter { it.isNotBlank() }.joinToString(" ")
                        .ifBlank { firstName.ifBlank { "Telegram User" } }
                    mutableAuth.value = AuthState(AuthStep.READY, "Connected as $displayName", accountId)
                    updateAccountFromUser(me)
                }
            } catch (_: Exception) {
                mutableAuth.value = AuthState(AuthStep.UNSUPPORTED, "Could not verify your Telegram account. Reconnect to continue.")
            }
        }
        if (step == AuthStep.CLOSED) {
            clientId = 0
            initializing.set(false)
            receiveJob?.cancel()
            files.clear()
            sentMessages.clear()
            sendErrors.clear()
            profilePhotoFileId = 0
            mutableAccountInfo.value = null
        }
    }

    private fun setupFailure() { mutableAuth.value = AuthState(AuthStep.SETUP_REQUIRED, "TDLib initialization failed. Check the Telegram API credentials in Settings and the matching native build. Existing session data has been preserved.") }
    suspend fun submit(value: String) {
        val request = when (auth.value.step) {
            AuthStep.PHONE -> { require(value.matches(Regex("\\+[1-9][0-9]{6,14}"))) { "Include the country code, beginning with +." }; td("setAuthenticationPhoneNumber", "phone_number" to value, "settings" to td("phoneNumberAuthenticationSettings")) }
            AuthStep.CODE -> { require(value.isNotBlank()) { "Enter your verification code." }; td("checkAuthenticationCode", "code" to value) }
            AuthStep.PASSWORD -> { require(value.isNotEmpty()) { "Enter your password." }; td("checkAuthenticationPassword", "password" to value) }
            AuthStep.EMAIL -> { require(android.util.Patterns.EMAIL_ADDRESS.matcher(value).matches()) { "Enter a valid email address." }; td("setAuthenticationEmailAddress", "email_address" to value) }
            AuthStep.EMAIL_CODE -> td("checkAuthenticationEmailCode", "code" to td("emailAddressAuthenticationCode", "code" to value))
            else -> error("Authentication is not ready for input.")
        }
        request(request)
    }
}
