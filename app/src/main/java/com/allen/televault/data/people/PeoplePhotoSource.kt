package com.allen.televault.data.people

import com.allen.televault.data.local.CloudFileEntity
import com.allen.televault.domain.model.DevicePhoto
import com.allen.televault.domain.people.FaceMath

data class PeopleMediaReference(val cloudKey: String?, val deviceUri: String?)

data class PeoplePhotoSource(val device: DevicePhoto?, val cloud: CloudFileEntity?) {
    val key: String get() = cloud?.key ?: requireNotNull(device).uri
    val signature: String get() = cloud?.let { "${FaceMath.VERSION}:cloud:${it.sha256}:${it.size}" }
        ?: requireNotNull(device).let { "${FaceMath.VERSION}:device:${it.size}:${it.modifiedAt}:${it.generationModified}" }

    companion object {
        fun build(account: Long, chat: Long, references: List<PeopleMediaReference>, photos: List<DevicePhoto>, files: List<CloudFileEntity>, includeCloud: Boolean): List<PeoplePhotoSource> {
            val devices = photos.filter { it.mimeType.startsWith("image/") }.associateBy { it.uri }
            val cloud = files.filter { it.accountId == account && it.chatId == chat && it.mimeType.startsWith("image/") && it.sha256?.matches(Regex("[a-f0-9]{64}")) == true }.associateBy { it.key }
            return references.mapNotNull { reference ->
                val local = reference.deviceUri?.let(devices::get)
                val remote = reference.cloudKey?.let(cloud::get)
                if (local == null && (!includeCloud || remote == null)) null else PeoplePhotoSource(local, remote)
            }.groupBy { it.key }.values.map { candidates -> candidates.firstOrNull { it.device != null } ?: candidates.first() }
        }
    }
}
