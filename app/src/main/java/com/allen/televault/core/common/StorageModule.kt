package com.allen.televault.core.common

import android.content.Context
import androidx.room.Room
import com.allen.televault.data.local.*
import com.allen.televault.domain.repository.CloudStorageProvider
import com.allen.televault.telegram.storage.TelegramStorageProvider
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object StorageModule {
    @Provides @Singleton fun database(@ApplicationContext context: Context): VaultDatabase =
        Room.databaseBuilder(context, VaultDatabase::class.java, "televault.db")
            .addMigrations(VaultDatabase.MIGRATION_1_2, VaultDatabase.MIGRATION_2_3, VaultDatabase.MIGRATION_3_4, VaultDatabase.MIGRATION_4_5, VaultDatabase.MIGRATION_5_6, VaultDatabase.MIGRATION_6_7, VaultDatabase.MIGRATION_7_8, VaultDatabase.MIGRATION_8_9).build()
    @Provides fun dao(database: VaultDatabase): VaultDao = database.dao()
    @Provides @Singleton fun provider(real: TelegramStorageProvider): CloudStorageProvider = real
}
