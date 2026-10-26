package com.allen.televault.data.repository

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent

@EntryPoint
@InstallIn(SingletonComponent::class)
interface TransferDependencies { fun repository(): VaultRepository }

class TransferWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result {
        val id = inputData.getString("id") ?: return Result.failure()
        val repository = EntryPointAccessors.fromApplication(applicationContext, TransferDependencies::class.java).repository()
        try { setForeground(TransferNotifications.foreground(applicationContext, 3200, "Transferring your file")) }
        catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
        catch (_: Exception) { return if (runAttemptCount < 3) Result.retry() else Result.failure() }
        val completed = repository.executeTransfer(id)
        // Failures are persisted and explicitly retried by the user; never blindly resend an ambiguous upload.
        return if (completed) Result.success() else Result.failure()
    }
}
