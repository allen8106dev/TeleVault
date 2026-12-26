package com.allen.televault.data.preferences

import android.content.Context
import androidx.datastore.preferences.core.*
import androidx.datastore.preferences.preferencesDataStore
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.*
import javax.inject.Inject
import javax.inject.Singleton

private val Context.vaultDataStore by preferencesDataStore("vault_preferences")
data class Preferences(val onboarded: Boolean = false, val theme: String = "system", val wifiOnly: Boolean = true, val chargingOnly: Boolean = false,
    val cacheMb: Int = 128, val setupPending: Boolean = false)

data class BackupPreferences(val enabled: Boolean = false, val paused: Boolean = false, val videos: Boolean = false,
    val albums: Set<String> = emptySet(), val account: Long = 0, val chat: Long = 0)

@Singleton
class VaultPreferences @Inject constructor(@param:ApplicationContext private val context: Context) {
    private val store get() = context.vaultDataStore
    val values: Flow<Preferences> = store.data.map { p -> Preferences(p[booleanPreferencesKey("onboarded")] ?: false, p[stringPreferencesKey("theme")] ?: "system", p[booleanPreferencesKey("wifi")] ?: true, p[booleanPreferencesKey("charging")] ?: false, (p[intPreferencesKey("cache_mb")] ?: 128).coerceIn(64, 128), p[booleanPreferencesKey("setup_pending")] ?: false) }
    val backup: Flow<BackupPreferences> = store.data.map { p -> BackupPreferences(
        p[booleanPreferencesKey("backup_enabled")] ?: false, p[booleanPreferencesKey("backup_paused")] ?: false,
        p[booleanPreferencesKey("backup_videos")] ?: false, p[stringSetPreferencesKey("backup_albums")] ?: emptySet(),
        p[longPreferencesKey("backup_account")] ?: 0, p[longPreferencesKey("backup_chat")] ?: 0) }
    suspend fun backup(value: BackupPreferences) { store.edit {
        it[booleanPreferencesKey("backup_enabled")] = value.enabled
        it[booleanPreferencesKey("backup_paused")] = value.paused
        it[booleanPreferencesKey("backup_videos")] = value.videos
        it[stringSetPreferencesKey("backup_albums")] = value.albums
        it[longPreferencesKey("backup_account")] = value.account
        it[longPreferencesKey("backup_chat")] = value.chat
    } }
    suspend fun cacheLimit(mb: Int) { require(mb in setOf(64, 128)); store.edit { it[intPreferencesKey("cache_mb")] = mb } }
    suspend fun notificationPromptShown(): Boolean = store.data.first()[booleanPreferencesKey("transfer_notifications_asked")] == true
    suspend fun markNotificationPromptShown() {
        store.edit { it[booleanPreferencesKey("transfer_notifications_asked")] = true }
    }
    suspend fun completeOnboarding(setup: Boolean = true) { store.edit {
        it[booleanPreferencesKey("onboarded")] = true
        it[booleanPreferencesKey("setup_pending")] = setup
    } }
    suspend fun completeSetup() { store.edit { it[booleanPreferencesKey("setup_pending")] = false } }
    suspend fun theme(value: String) { require(value in setOf("system", "light", "dark")); store.edit { it[stringPreferencesKey("theme")] = value } }
    suspend fun wifi(value: Boolean) { store.edit { it[booleanPreferencesKey("wifi")] = value } }
    suspend fun charging(value: Boolean) { store.edit { it[booleanPreferencesKey("charging")] = value } }
    suspend fun destination(accountId: Long): Long = store.data.first()[longPreferencesKey("destination_$accountId")] ?: 0
    suspend fun destination(accountId: Long, chatId: Long) { store.edit { it[longPreferencesKey("destination_$accountId")] = chatId } }
    // Durable creation intent prevents an ambiguous network result from creating duplicate channels.
    suspend fun creationPending(accountId: Long): Boolean = store.data.first()[booleanPreferencesKey("creating_$accountId")] ?: false
    suspend fun creationPending(accountId: Long, pending: Boolean) { store.edit { it[booleanPreferencesKey("creating_$accountId")] = pending } }
}
