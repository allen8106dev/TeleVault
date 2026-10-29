package com.allen.televault.data.local

/** Only MediaStore rows belong in the device gallery; retained app files are viewer caches. */
object GalleryLocalCopyPolicy {
    fun isDeviceMediaUri(path: String?): Boolean = path?.startsWith("content://media/") == true
}
