package com.allen.televault.domain.model

enum class AuthStep { STARTING, SETUP_REQUIRED, PHONE, CODE, PASSWORD, EMAIL, EMAIL_CODE, READY, CLOSING, CLOSED, UNSUPPORTED }
data class AuthState(val step: AuthStep = AuthStep.STARTING, val detail: String = "Preparing your connection", val accountId: Long = 0)

object AuthorizationMapper {
    fun step(type: String): AuthStep = when (type) {
        "authorizationStateWaitTdlibParameters" -> AuthStep.STARTING
        "authorizationStateWaitPhoneNumber" -> AuthStep.PHONE
        "authorizationStateWaitCode" -> AuthStep.CODE
        "authorizationStateWaitPassword" -> AuthStep.PASSWORD
        "authorizationStateWaitEmailAddress" -> AuthStep.EMAIL
        "authorizationStateWaitEmailCode" -> AuthStep.EMAIL_CODE
        "authorizationStateReady" -> AuthStep.READY
        "authorizationStateLoggingOut", "authorizationStateClosing" -> AuthStep.CLOSING
        "authorizationStateClosed" -> AuthStep.CLOSED
        else -> AuthStep.UNSUPPORTED
    }
}

enum class TransferState { QUEUED, PREPARING, UPLOADING, DOWNLOADING, VERIFYING, COMPLETED, FAILED, CANCELLED }
enum class TransferDirection { UPLOAD, DOWNLOAD }

open class CloudOperationException(message: String, val transient: Boolean, val retryAfterSeconds: Long? = null, val rateLimited: Boolean = false, val resourceMissing: Boolean = false) : Exception(message)

object TransferRules {
    val terminal = setOf(TransferState.COMPLETED, TransferState.FAILED, TransferState.CANCELLED)
    fun permits(from: TransferState, to: TransferState): Boolean = when (from) {
        TransferState.QUEUED -> to in setOf(TransferState.PREPARING, TransferState.CANCELLED, TransferState.FAILED)
        TransferState.PREPARING -> to in setOf(TransferState.UPLOADING, TransferState.DOWNLOADING, TransferState.COMPLETED, TransferState.FAILED, TransferState.CANCELLED)
        TransferState.UPLOADING, TransferState.DOWNLOADING -> to in setOf(TransferState.VERIFYING, TransferState.FAILED, TransferState.CANCELLED)
        TransferState.VERIFYING -> to in terminal
        TransferState.FAILED, TransferState.CANCELLED -> to == TransferState.QUEUED
        TransferState.COMPLETED -> false
    }
    fun requireTransition(from: TransferState, to: TransferState) = require(permits(from, to)) { "Invalid transfer transition: $from -> $to" }
}

data class CloudFile(
    val id: String, val accountId: Long, val chatId: Long, val messageId: Long,
    val telegramFileId: Int, val name: String, val mimeType: String, val size: Long,
    val createdAt: Long, val uploadedAt: Long, val sha256: String?, val folder: String = "",
    val localPath: String? = null, val folderId: String? = null,
) { val isMedia: Boolean get() = mimeType.startsWith("image/") || mimeType.startsWith("video/") }

data class Destination(val id: Long, val title: String)
data class DevicePhoto(val uri: String, val name: String, val mimeType: String, val createdAt: Long, val size: Long = 0, val modifiedAt: Long = 0, val album: String = "", val generationModified: Long = 0)

data class AccountInfo(
    val accountId: Long = 0,
    val firstName: String = "",
    val lastName: String = "",
    val displayName: String = "",
    val username: String? = null,
    val phoneNumber: String? = null,
    val profilePhotoPath: String? = null,
)

data class CloudStorageStats(val fileCount: Int = 0, val totalBytes: Long = 0L)

fun humanSize(bytes: Long): String = when {
    bytes < 1024 -> "$bytes B"
    bytes < 1024 * 1024 -> "%.1f KB".format(bytes / 1024.0)
    bytes < 1024L * 1024 * 1024 -> "%.1f MB".format(bytes / (1024.0 * 1024))
    else -> "%.2f GB".format(bytes / (1024.0 * 1024 * 1024))
}
