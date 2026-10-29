package com.allen.televault.data.local

enum class MediaStorageIndicator {
    NONE,
    CLOUD,
}

/**
 * Authoritative policy for media storage status indicators:
 * | Local copy | Verified cloud copy | Indicator       |
 * | Yes        | No                  | No logo         |
 * | Yes        | Yes                 | Cloud logo only |
 * | No         | Yes                 | Cloud logo      |
 * | No         | No                  | No logo         |
 *
 * Phone/device logos are never displayed for media items.
 */
object MediaStatusPolicy {
    fun storageIndicator(hasLocal: Boolean, hasVerifiedCloud: Boolean): MediaStorageIndicator =
        if (hasVerifiedCloud) MediaStorageIndicator.CLOUD else MediaStorageIndicator.NONE

    fun showPhoneLogo(hasLocal: Boolean, hasVerifiedCloud: Boolean): Boolean = false
}
