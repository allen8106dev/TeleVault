package com.allen.televault.data.repository

import android.content.Context
import androidx.work.*
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CancellationException
import java.util.concurrent.TimeUnit

@EntryPoint
@InstallIn(SingletonComponent::class)
interface LibraryDependencies { fun recovery(): LibraryRecovery }

class LibraryCopyWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val recovery = EntryPointAccessors.fromApplication(applicationContext, LibraryDependencies::class.java).recovery()
        return try {
            recovery.daily(inputData.getLong("account", 0), inputData.getLong("chat", 0))
            Result.success()
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { Result.failure() }
    }

    companion object {
        internal fun schedule(context: Context, account: Long, chat: Long, enabled: Boolean) {
            val work = WorkManager.getInstance(context)
            val name = "library-copy-$account-$chat"
            if (!enabled) {
                work.cancelUniqueWork(name)
                return
            }
            val request = PeriodicWorkRequestBuilder<LibraryCopyWorker>(24, TimeUnit.HOURS)
                .setInitialDelay(24, TimeUnit.HOURS)
                .setInputData(workDataOf("account" to account, "chat" to chat))
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.UNMETERED)
                    .setRequiresBatteryNotLow(true).build())
                .build()
            work.enqueueUniquePeriodicWork(name, ExistingPeriodicWorkPolicy.UPDATE, request)
        }
    }
}
