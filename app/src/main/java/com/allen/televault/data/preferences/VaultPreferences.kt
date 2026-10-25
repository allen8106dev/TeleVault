package com.allen.televault.data.preferences

import android.content.Context
import androidx.datastore.preferences.core.*
import androidx.datastore.preferences.preferencesDataStore
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.*
import javax.inject.Inject
import javax.inject.Singleton

private val Context.vaultDataStore by preferencesDataStore("vault_preferences")
data class Preferences(val onboarded: Boolean = false, val theme: String = "system", val wifiOnly: Boolean = true, val chargingOnly: Boolean = false)

@Singleton
class VaultPreferences @Inject constructor(@param:ApplicationContext private val context: Context) {
    private val store get() = context.vaultDataStore
    val values: Flow<Preferences> = store.data.map { p -> Preferences(p[booleanPreferencesKey("onboarded")] ?: false, p[stringPreferencesKey("theme")] ?: "system", p[booleanPreferencesKey("wifi")] ?: true, p[booleanPreferencesKey("charging")] ?: false) }
    suspend fun completeOnboarding() { store.edit { it[booleanPreferencesKey("onboarded")] = true } }
    suspend fun theme(value: String) { require(value in setOf("system", "light", "dark")); store.edit { it[stringPreferencesKey("theme")] = value } }
    suspend fun wifi(value: Boolean) { store.edit { it[booleanPreferencesKey("wifi")] = value } }
    suspend fun charging(value: Boolean) { store.edit { it[booleanPreferencesKey("charging")] = value } }
    suspend fun destination(accountId: Long): Long = store.data.first()[longPreferencesKey("destination_$accountId")] ?: 0
    suspend fun destination(accountId: Long, chatId: Long) { store.edit { it[longPreferencesKey("destination_$accountId")] = chatId } }
    // Durable creation intent prevents an ambiguous network result from creating duplicate channels.
    suspend fun creationPending(accountId: Long): Boolean = store.data.first()[booleanPreferencesKey("creating_$accountId")] ?: false
    suspend fun creationPending(accountId: Long, pending: Boolean) { store.edit { it[booleanPreferencesKey("creating_$accountId")] = pending } }
}
