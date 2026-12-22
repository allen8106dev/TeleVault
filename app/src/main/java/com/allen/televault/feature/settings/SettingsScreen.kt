package com.allen.televault.feature.settings

import com.allen.televault.core.common.pageEntrance
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.animation.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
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
import androidx.compose.ui.platform.LocalContext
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
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers

@Composable
internal fun SettingsScreen(
    vm: VaultViewModel,
    prefs: Preferences,
    auth: AuthState,
    destination: Destination?,
    busy: Boolean,
    initialSection: String? = null,
    onSetupFinished: (Boolean) -> Unit = {},
    requestedSection: String? = null,
    onSectionRequestHandled: () -> Unit = {},
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val candidates by vm.candidates.collectAsStateWithLifecycle()
    val cache by vm.cacheBytes.collectAsStateWithLifecycle()
    var section by rememberSaveable { mutableStateOf(initialSection) }
    LaunchedEffect(section) { if (section == "Storage") vm.refreshCache() }
    var create by remember { mutableStateOf(false) }
    var logout by remember { mutableStateOf(false) }
    var info by remember { mutableStateOf<String?>(null) }
    var channelId by rememberSaveable(stateSaver = NonNullStringStateSaver) { mutableStateOf("") }
    val index by vm.lastIndex.collectAsStateWithLifecycle()
    LaunchedEffect(requestedSection) {
        if (requestedSection != null) { section = requestedSection; onSectionRequestHandled() }
    }
    LaunchedEffect(auth.step, destination?.id) {
        if (section == "Account" && auth.step == AuthStep.READY && destination == null) section = "Private Storage"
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
    val pageScroll = rememberLazyListState()
    com.allen.televault.core.common.TrackScrolling(pageScroll)
    LazyColumn(modifier = Modifier.pageEntrance(section), state = pageScroll, contentPadding = PaddingValues(bottom = 28.dp)) {
        if (prefs.setupPending) item {
            Surface(Modifier.fillMaxWidth().padding(16.dp), shape = RoundedCornerShape(20.dp), color = MaterialTheme.colorScheme.primaryContainer) {
                Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Welcome to your vault", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
                    Text("Three steps, then you’re ready. You can browse Photos at any time.")
                    val connected = auth.step == AuthStep.READY
                    val storage = connected && destination != null
                    val recovered = storage && index != null
                    listOf(
                        Triple("1. Connect Telegram", connected, "Account"),
                        Triple("2. Choose private storage", storage, "Private Storage"),
                        Triple("3. Recover your cloud library", recovered, "Private Storage"),
                    ).forEach { (label, done, target) ->
                        TextButton(onClick = { section = target }, enabled = target == "Account" || connected) {
                            Icon(if (done) Icons.Default.CheckCircle else Icons.Default.RadioButtonUnchecked, null, Modifier.size(20.dp))
                            Spacer(Modifier.width(8.dp)); Text(label)
                        }
                    }
                    if (storage && !recovered) Text("Use Rebuild cloud index below to check your chosen channel, including an empty new vault.", style = MaterialTheme.typography.bodySmall)
                    if (recovered) {
                        Button(onClick = { onSetupFinished(true) }, enabled = !busy, modifier = Modifier.fillMaxWidth()) { Text("Set up optional automatic backup") }
                        OutlinedButton(onClick = { onSetupFinished(false) }, enabled = !busy, modifier = Modifier.fillMaxWidth()) { Text("Start browsing photos") }
                        Text("Automatic backup stays off until you review and enable it.", style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }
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
                                if (auth.step == AuthStep.SETUP_REQUIRED) TelegramApiSetup(vm::configureTelegramApi)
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
                            supportingContent = { Text("Kept for faster viewing. TeleVault trims these copies automatically only when device storage is low.") },
                            trailingContent = {
                                TextButton(
                                    onClick = vm::releaseTelegramMediaCache,
                                    enabled = !busy && auth.step == AuthStep.READY && destination != null,
                                ) { Text("Clear now") }
                            },
                        )
                    }
                    item { Text("Cache limit", Modifier.padding(start = 20.dp, top = 8.dp), style = MaterialTheme.typography.titleSmall) }
                    item { Row(Modifier.padding(horizontal = 20.dp).horizontalScroll(com.allen.televault.core.common.rememberTrackedScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf(64, 128).forEach { mb -> FilterChip(prefs.cacheMb == mb, onClick = { vm.cacheLimit(mb) }, label = { Text("$mb MB") }, enabled = !busy) }
                    } }
                    item { Text("This is local device cache usage. It does not measure your Telegram cloud library.", Modifier.padding(horizontal = 20.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                }
                "About" -> {
                    item { SettingsLink("People models & licenses", Icons.Default.Face) {
                        scope.launch {
                            info = withContext(Dispatchers.IO) {
                                "People uses OpenCV YuNet (MIT) and SFace (Apache 2.0), pinned to OpenCV Zoo commit 47534e27c9851bb1128ccc0102f1145e27f23f98. Models are downloaded only after consent and checked against their published Git LFS SHA-256 hashes. Inference runs locally using Microsoft ONNX Runtime 1.23.2 (MIT). Photos, face features, names, and groups are not sent to a recognition service. Groups and names are local to this installation and are not recovered from Telegram.\n\nSources: https://github.com/opencv/opencv_zoo and https://github.com/microsoft/onnxruntime\n\n" +
                                    listOf("face_detection_yunet", "face_recognition_sface", "onnxruntime").joinToString("\n\n") { name ->
                                        context.assets.open("people-licenses/$name.txt").bufferedReader().use { it.readText() }
                                    }
                            }
                        }
                    } }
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
    info?.let { text -> AlertDialog(onDismissRequest = { info = null }, title = { Text("About TeleVault") }, text = { Text(text, Modifier.verticalScroll(com.allen.televault.core.common.rememberTrackedScrollState())) }, confirmButton = { TextButton(onClick = { info = null }) { Text("Done") } }) }
}

@Composable
private fun TelegramApiSetup(save: (String, String) -> Unit) {
    val context = LocalContext.current
    var apiId by remember { mutableStateOf("") }
    var apiHash by remember { mutableStateOf("") }
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("Telegram API credentials", style = MaterialTheme.typography.titleSmall)
        Text("Create an application at my.telegram.org/apps. These credentials are supplied by Telegram and are separate from your Telegram phone number and sign-in code.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        OutlinedButton(
            onClick = {
                runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://my.telegram.org/apps"))) }
                    .onFailure { Toast.makeText(context, "No browser is available to open Telegram's API page.", Toast.LENGTH_LONG).show() }
            },
            modifier = Modifier.fillMaxWidth(),
        ) { Text("Get API ID and hash") }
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
