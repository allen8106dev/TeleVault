package com.allen.televault.feature.settings

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.animation.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.*
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.*
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.compose.*
import com.allen.televault.BuildConfig
import com.allen.televault.data.local.*
import com.allen.televault.data.preferences.Preferences
import com.allen.televault.domain.model.*
import com.allen.televault.feature.home.VaultViewModel
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import com.allen.televault.core.navigation.NonNullStringStateSaver
import com.allen.televault.feature.photos.FreeUpSpaceScreen

@Composable
internal fun SettingsScreen(
    vm: VaultViewModel,
    prefs: Preferences,
    auth: AuthState,
    destination: Destination?,
    busy: Boolean,
    openAccountPage: Boolean = false,
    onAccountPageOpened: () -> Unit = {},
) {
    val candidates by vm.candidates.collectAsStateWithLifecycle()
    val cache by vm.cacheBytes.collectAsStateWithLifecycle()
    var section by rememberSaveable { mutableStateOf<String?>(null) }
    var create by remember { mutableStateOf(false) }
    var logout by remember { mutableStateOf(false) }
    var info by remember { mutableStateOf<String?>(null) }
    var channelId by rememberSaveable(stateSaver = NonNullStringStateSaver) { mutableStateOf("") }
    LaunchedEffect(openAccountPage) {
        if (openAccountPage) {
            section = "Account"
            onAccountPageOpened()
        }
    }
    BackHandler(enabled = section != null) { section = null }
    val sections = listOf(
        Triple("Account", Icons.Default.AccountCircle, "Telegram connection and sign-in"),
        Triple("Private Storage", Icons.Default.Cloud, "Your selected storage destination"),
        Triple("Network", Icons.Default.Wifi, "Transfer network preferences"),
        Triple("Appearance", Icons.Default.Palette, "Theme and display"),
        Triple("Storage", Icons.Default.Storage, "Local cache and space"),
        Triple("About", Icons.Default.Info, "Version, privacy, and licenses"),
    )
    LazyColumn(contentPadding = PaddingValues(bottom = 28.dp)) {
        if (section == null) {
            item { Text("Settings", Modifier.padding(start = 20.dp, top = 20.dp, bottom = 8.dp), style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold) }
            items(sections, key = { it.first }) { (title, icon, subtitle) ->
                ListItem(modifier = Modifier.clickable { section = title }, headlineContent = { Text(title) },
                    supportingContent = { Text(subtitle) }, leadingContent = { Icon(icon, null, tint = MaterialTheme.colorScheme.primary) },
                    trailingContent = { Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null) })
            }
        } else {
            item {
                Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = { section = null }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back to Settings") }
                    Text(section.orEmpty(), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
                }
            }
            when (section) {
                "Free up space" -> item { FreeUpSpaceScreen(vm, auth, destination) }
                "Account" -> {
                    item {
                        Surface(Modifier.padding(horizontal = 20.dp), shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surfaceContainerLow) {
                            Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                    Icon(Icons.Default.AccountCircle, null, tint = MaterialTheme.colorScheme.primary)
                                    Text(if (auth.step == AuthStep.READY) "Telegram connected" else "Connect your Telegram", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                                }
                                Text(auth.detail, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                if (auth.step == AuthStep.SETUP_REQUIRED) TelegramApiSetup(vm::configureTelegramApi) {
                                    vm.message.value = "No browser could open Telegram's API tools. Open https://my.telegram.org/apps in a browser, then enter the API ID and hash here."
                                }
                                if (auth.accountId != 0L) Text("Account ID ${auth.accountId}", style = MaterialTheme.typography.bodySmall)
                                if (auth.step in setOf(AuthStep.PHONE, AuthStep.CODE, AuthStep.PASSWORD, AuthStep.EMAIL, AuthStep.EMAIL_CODE)) AuthenticationInput(auth, busy, vm::authenticate)
                                if (auth.step == AuthStep.CLOSED) Button(onClick = vm::connect, enabled = !busy) { Text("Connect Telegram") }
                                if (auth.step == AuthStep.READY) TextButton(onClick = { logout = true }, enabled = !busy) { Text("Sign out") }
                                else if (auth.step !in setOf(AuthStep.SETUP_REQUIRED, AuthStep.CLOSED, AuthStep.STARTING, AuthStep.CLOSING)) TextButton(onClick = vm::cancelLogin, enabled = !busy) { Text("Cancel connection") }
                            }
                        }
                    }
                }
                "Private Storage" -> {
                    item {
                        Column(Modifier.padding(horizontal = 20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            Text(destination?.let { "${it.title} · ${it.id}" } ?: "No storage channel selected", fontWeight = FontWeight.SemiBold)
                            Text("Private channel used for your cloud files.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            if (auth.step == AuthStep.READY && auth.accountId != 0L) {
                                OutlinedButton(onClick = vm::discover, enabled = !busy, modifier = Modifier.fillMaxWidth()) { Text("Find existing TeleVault storage") }
                                candidates.forEach { candidate -> OutlinedButton(onClick = { vm.select(candidate.id) }, enabled = !busy, modifier = Modifier.fillMaxWidth()) { Text("Use ${candidate.title} · ${candidate.id}") } }
                                OutlinedTextField(channelId, { channelId = it }, label = { Text("Existing private channel ID (optional)") }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), modifier = Modifier.fillMaxWidth())
                                if (channelId.toLongOrNull() != null) TextButton(onClick = { channelId.toLongOrNull()?.let(vm::select) }, enabled = !busy) { Text("Verify and use this destination") }
                                if (destination == null) Button(onClick = { create = true }, enabled = !busy, modifier = Modifier.fillMaxWidth()) { Text("Create private storage…") }
                                else OutlinedButton(onClick = vm::rebuild, enabled = !busy, modifier = Modifier.fillMaxWidth()) { Icon(Icons.Default.Sync, null); Spacer(Modifier.width(8.dp)); Text("Rebuild cloud index") }
                            }
                        }
                    }
                }
                "Network" -> {
                    item { SettingToggle("Wi-Fi only", "Use Wi-Fi for uploads and downloads.", prefs.wifiOnly, vm::wifi, busy) }
                    item { SettingToggle("Only while charging", "Wait to transfer until the phone is charging.", prefs.chargingOnly, vm::charging, busy) }
                }
                "Appearance" -> item {
                    Column(Modifier.padding(horizontal = 20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Theme", style = MaterialTheme.typography.titleSmall)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            listOf("system" to "System", "light" to "Light", "dark" to "Dark").forEach { (value, label) ->
                                FilterChip(prefs.theme == value, { vm.theme(value) }, label = { Text(label) }, enabled = !busy)
                            }
                        }
                    }
                }
                "Storage" -> {
                    item { SettingsLink("Free up space", Icons.Default.CleaningServices) { section = "Free up space" } }
                    item { ListItem(headlineContent = { Text("Temporary media cache") }, supportingContent = { Text("${humanSize(cache)} used · Cached previews and verified media") }, trailingContent = { TextButton(onClick = vm::clearCache, enabled = !busy) { Text("Clear cache") } }) }
                    item {
                        ListItem(
                            headlineContent = { Text("Telegram local copies") },
                            supportingContent = { Text("Targets about 128 MB of Telegram files. While open and connected, TeleVault trims on launch and every 6 hours; cloud files can be downloaded again. Clear now removes local copies immediately.") },
                            trailingContent = {
                                TextButton(
                                    onClick = vm::releaseTelegramMediaCache,
                                    enabled = !busy && auth.step == AuthStep.READY && destination != null,
                                ) { Text("Clear now") }
                            },
                        )
                    }
                    item { Text("Cache limit", Modifier.padding(start = 20.dp, top = 8.dp), style = MaterialTheme.typography.titleSmall) }
                    item { Row(Modifier.padding(horizontal = 20.dp).horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf(64, 128).forEach { mb -> FilterChip(prefs.cacheMb == mb, onClick = { vm.cacheLimit(mb) }, label = { Text("$mb MB") }, enabled = !busy) }
                    } }
                    item { Text("This is local device cache usage. It does not measure your Telegram cloud library.", Modifier.padding(horizontal = 20.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                }
                "About" -> {
                    item { ListItem(headlineContent = { Text("TeleVault ${BuildConfig.VERSION_NAME}") }, supportingContent = { Text("Private file storage using your Telegram account") }, leadingContent = { Icon(Icons.Default.CloudQueue, null) }) }
                    item { ListItem(headlineContent = { Text("Developer") }, supportingContent = { Text("Allen Joseph") }, leadingContent = { Icon(Icons.Default.Person, null) }) }
                    item { SettingsLink("Privacy & storage limits", Icons.Default.PrivacyTip) { info = "TeleVault is an independent third-party app, not affiliated with Telegram. Selected files are uploaded directly through your own Telegram account to your approved private channel. Authentication stays in app-private TDLib storage; TeleVault has no separate server, ads, or analytics. Telegram cloud storage is not end-to-end encrypted. Telegram's terms, quotas, API restrictions, and account limits apply. This version uses a conservative 2 GB file limit. Keep an independent backup of important files. Permissions are requested only for browsing your device library; the photo picker needs no broad library access. Uninstalling removes local preferences and session data; recover files by choosing your original channel and rebuilding its index." } }
                    item { SettingsLink("Open-source acknowledgements", Icons.Default.Code) { info = "TDLib — Boost Software License 1.0 (Telegram). Kotlin, AndroidX, Jetpack Compose, Material 3, Room, DataStore, WorkManager, Hilt — Apache License 2.0. Coil — Apache License 2.0. Official TDLib source and license are recorded in docs/tdlib." } }
                }
            }
        }
    }
    if (create) AlertDialog(onDismissRequest = { create = false }, title = { Text("Create your private storage?") },
        text = { Text("TeleVault will create one private Telegram channel named TeleVault in your account. Only you will be a member. It will check for existing storage first. Do not make this channel public or add other members.") },
        confirmButton = { TextButton(onClick = { create = false; vm.createDestination() }) { Text("Create channel") } }, dismissButton = { TextButton(onClick = { create = false }) { Text("Cancel") } })
    if (logout) AlertDialog(onDismissRequest = { logout = false }, title = { Text("Sign out of Telegram?") }, text = { Text("Active transfers will stop. Cloud files stay in your private channel. Reconnect the same account to access them again.") },
        confirmButton = { TextButton(onClick = { logout = false; vm.logout() }) { Text("Sign out") } }, dismissButton = { TextButton(onClick = { logout = false }) { Text("Stay connected") } })
    info?.let { text -> AlertDialog(onDismissRequest = { info = null }, title = { Text("About TeleVault") }, text = { Text(text, Modifier.verticalScroll(rememberScrollState())) }, confirmButton = { TextButton(onClick = { info = null }) { Text("Done") } }) }
}

@Composable
private fun TelegramApiSetup(save: (String, String) -> Unit, onOpenUnavailable: () -> Unit) {
    var apiId by remember { mutableStateOf("") }
    var apiHash by remember { mutableStateOf("") }
    val context = androidx.compose.ui.platform.LocalContext.current
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("Telegram API credentials", style = MaterialTheme.typography.titleSmall)
        Text("Sign in to Telegram's official API tools and create an app to get your API ID and API hash. These are separate from your phone number and sign-in code.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        OutlinedButton(onClick = {
            runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://my.telegram.org/apps"))) }
                .onFailure { onOpenUnavailable() }
        }, modifier = Modifier.fillMaxWidth()) {
            Icon(Icons.AutoMirrored.Filled.OpenInNew, contentDescription = null)
            Spacer(Modifier.width(8.dp))
            Text("Get API ID and hash from Telegram")
        }
        OutlinedTextField(apiId, { apiId = it.filter(Char::isDigit) }, label = { Text("API ID") }, singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), modifier = Modifier.fillMaxWidth())
        OutlinedTextField(apiHash, { apiHash = it.filter { c -> c.isLetterOrDigit() } }, label = { Text("API hash") }, singleLine = true,
            visualTransformation = PasswordVisualTransformation(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii), modifier = Modifier.fillMaxWidth())
        Button(onClick = { save(apiId, apiHash); apiId = ""; apiHash = "" },
            enabled = apiId.toIntOrNull()?.let { it > 0 } == true && apiHash.matches(Regex("[a-fA-F0-9]{32}")),
            modifier = Modifier.fillMaxWidth()) { Text("Save securely and connect") }
        Text("The hash is encrypted with Android Keystore and is not synced or included in app backups.",
            style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}


@Composable
private fun AuthenticationInput(auth: AuthState, busy: Boolean, submit: (String) -> Unit) {
    // Never save passwords or codes into SavedStateHandle, rememberSaveable, or preferences.
    var value by remember(auth.step) { mutableStateOf("") }
    val password = auth.step == AuthStep.PASSWORD
    val label = when (auth.step) { AuthStep.PHONE -> "Phone number with country code"; AuthStep.PASSWORD -> "Two-step verification password"; AuthStep.EMAIL -> "Email address"; else -> "Verification code" }
    OutlinedTextField(value, { value = it }, singleLine = true, enabled = !busy, label = { Text(label) },
        visualTransformation = if (password) PasswordVisualTransformation() else VisualTransformation.None,
        keyboardOptions = KeyboardOptions(keyboardType = when (auth.step) { AuthStep.PHONE -> KeyboardType.Phone; AuthStep.PASSWORD -> KeyboardType.Password; AuthStep.EMAIL -> KeyboardType.Email; else -> KeyboardType.Text }), modifier = Modifier.fillMaxWidth())
    Button(onClick = { val submitted = value; value = ""; submit(submitted) }, enabled = !busy && value.isNotBlank(), modifier = Modifier.fillMaxWidth()) { Text("Continue securely") }
}

@Composable private fun SectionLabel(title: String) { Text(title, Modifier.padding(start = 20.dp, top = 24.dp, bottom = 10.dp), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold) }
@Composable private fun SettingToggle(title: String, description: String, checked: Boolean, change: (Boolean) -> Unit, busy: Boolean) { ListItem(headlineContent = { Text(title) }, supportingContent = { Text(description) }, trailingContent = { Switch(checked, change, enabled = !busy) }) }
@Composable private fun SettingsLink(title: String, icon: ImageVector, action: () -> Unit) { ListItem(modifier = Modifier.clickable(onClick = action), headlineContent = { Text(title) }, leadingContent = { Icon(icon, null) }, trailingContent = { Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null) }) }
private fun toggle(values: Set<String>, key: String) = if (key in values) values - key else values + key
private fun date(value: Long) = SimpleDateFormat("d MMM yyyy", Locale.getDefault()).format(Date(value))
private fun month(value: Long) = SimpleDateFormat("MMMM yyyy", Locale.getDefault()).format(Date(value))
private fun fileIcon(mime: String): ImageVector = when { mime.startsWith("image/") -> Icons.Default.Image; mime.startsWith("video/") -> Icons.Default.Videocam; mime.startsWith("audio/") -> Icons.Default.AudioFile; mime == "application/pdf" -> Icons.Default.PictureAsPdf; mime.contains("zip") -> Icons.Default.FolderZip; else -> Icons.AutoMirrored.Filled.InsertDriveFile }
