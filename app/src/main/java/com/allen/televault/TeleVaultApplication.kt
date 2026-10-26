package com.allen.televault

import android.app.Application
import android.content.Context
import coil3.ImageLoader
import coil3.SingletonImageLoader
import coil3.video.VideoFrameDecoder
import com.allen.televault.domain.repository.CloudStorageProvider
import dagger.hilt.android.HiltAndroidApp
import javax.inject.Inject

@HiltAndroidApp
class TeleVaultApplication : Application(), SingletonImageLoader.Factory {
    @Inject lateinit var storage: CloudStorageProvider
    @Inject lateinit var backup: com.allen.televault.data.repository.BackupRepository
    override fun onCreate() { super.onCreate(); storage.start(); backup.start() }
    override fun newImageLoader(context: Context): ImageLoader = ImageLoader.Builder(context)
        .components { add(VideoFrameDecoder.Factory()) }.build()
}
