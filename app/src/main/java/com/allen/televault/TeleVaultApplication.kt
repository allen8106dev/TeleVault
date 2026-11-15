package com.allen.televault

import android.app.Application
import android.content.Context
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import coil3.ImageLoader
import coil3.SingletonImageLoader
import coil3.video.VideoFrameDecoder
import com.allen.televault.data.local.DeviceGridThumbnail
import com.allen.televault.domain.repository.CloudStorageProvider
import dagger.hilt.android.HiltAndroidApp
import javax.inject.Inject
import java.util.concurrent.TimeUnit

@HiltAndroidApp
class TeleVaultApplication : Application(), SingletonImageLoader.Factory {
    @Inject lateinit var storage: CloudStorageProvider
    @Inject lateinit var backup: com.allen.televault.data.repository.BackupRepository
    @Inject lateinit var peopleAutomation: com.allen.televault.data.people.PeopleAutomation
    override fun onCreate() {
        super.onCreate()
        storage.start()
        backup.start()
        peopleAutomation.start()
        val work = WorkManager.getInstance(this)
        work.enqueueUniqueWork(
            "upload-staging-cleanup-startup",
            ExistingWorkPolicy.KEEP,
            OneTimeWorkRequestBuilder<com.allen.televault.data.repository.UploadStagingCleanupWorker>().build(),
        )
        work.enqueueUniquePeriodicWork(
            "upload-staging-cleanup-periodic",
            ExistingPeriodicWorkPolicy.KEEP,
            PeriodicWorkRequestBuilder<com.allen.televault.data.repository.UploadStagingCleanupWorker>(6, TimeUnit.HOURS).build(),
        )
    }
    override fun newImageLoader(context: Context): ImageLoader = ImageLoader.Builder(context)
        .components {
            add(VideoFrameDecoder.Factory())
            if (android.os.Build.VERSION.SDK_INT >= 28) add(coil3.gif.AnimatedImageDecoder.Factory())
            else add(coil3.gif.GifDecoder.Factory())
            add(DeviceGridThumbnail.CacheKey())
            add(DeviceGridThumbnail.Factory())
        }.build()
}
