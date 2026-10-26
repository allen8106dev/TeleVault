package com.allen.televault.data.repository

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CancellationException

@EntryPoint
@InstallIn(SingletonComponent::class)
interface BackupDependencies { fun backup(): BackupRepository }

class BackupWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result {
        val repository = EntryPointAccessors.fromApplication(applicationContext, BackupDependencies::class.java).backup()
        return try {
            repository.runBatch(inputData.getLong("account", 0), inputData.getLong("chat", 0)) {
                setForeground(TransferNotifications.foreground(applicationContext, 3100, it))
            }
            Result.success()
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) {
            val account = inputData.getLong("account", 0)
            if (repository.hasKnownCooldown(account)) Result.success()
            else if (runAttemptCount < 3) Result.retry() else Result.failure()
        }
    }
}
