package com.allen.televault.feature.files

import android.content.ClipData
import android.content.Intent
import android.net.Uri
import com.allen.televault.data.local.CloudFileEntity
import com.allen.televault.feature.home.resolvedMimeType

/** Receives only the verified FileProvider URI prepared by VaultRepository. */
internal fun documentViewIntent(file: CloudFileEntity, uri: Uri): Intent = Intent(Intent.ACTION_VIEW)
    .setDataAndType(uri, file.resolvedMimeType())
    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    .apply { clipData = ClipData.newRawUri(file.name, uri) }
