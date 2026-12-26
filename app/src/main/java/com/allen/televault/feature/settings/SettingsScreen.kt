package com.allen.televault.feature.settings

import com.allen.televault.core.common.pageEntrance
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.animation.*
import androidx.compose.foundation.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.draw.clip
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
import androidx.compose.ui.unit.sp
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
    var create by remember(auth.accountId) { mutableStateOf(false) }
    var logout by remember { mutableStateOf(false) }
    var info by remember { mutableStateOf<String?>(null) }
    var name by remember(auth.accountId) { mutableStateOf("") }
    var search by remember(auth.accountId) { mutableStateOf(false) }
    var query by remember(auth.accountId) { mutableStateOf("") }
    var selection by remember(auth.accountId) { mutableStateOf<Destination?>(null) }
    val index by vm.lastIndex.collectAsStateWithLifecycle()
    LaunchedEffect(requestedSection) {
        if (requestedSection != null) { section = requestedSection; onSectionRequestHandled() }
    }
    LaunchedEffect(auth.step, destination?.id) {
        if (section == "Account" && auth.step == AuthStep.READY && (destination == null || prefs.setupPending)) section = "Private Storage"
    }
    BackHandler(enabled = section != null) { section = null }
    val sections = listOf(
        Triple("Account", Icons.Default.AccountCircle, "Telegram connection and sign-in"),
        Triple("Private Storage", Icons.Default.Cloud, "Your selected storage destination"),
        Triple("Library backup", Icons.Default.Lock, "People, albums and starred files"),
        Triple("Network", Icons.Default.Wifi, "Transfer network preferences"),
        Triple("Appearance", Icons.Default.Palette, "Theme and display"),
        Triple("Storage", Icons.Default.Storage, "Local cache and space"),
        Triple("About", Icons.Default.Info, "Version, privacy, and licenses"),
    )
    val pageScroll = key(section) { rememberLazyListState() }
    com.allen.televault.core.common.TrackScrolling(pageScroll)
    LazyColumn(modifier = Modifier.pageEntrance(section), state = pageScroll, contentPadding = PaddingValues(bottom = 28.dp)) {
        if (prefs.setupPending && section == null) item {
            ListItem(
                modifier = Modifier.clickable { section = if (auth.step == AuthStep.READY) "Private Storage" else "Account" },
                headlineContent = { Text("Finish setup") },
                leadingContent = { Icon(Icons.Default.CloudQueue, null) },
                trailingContent = { Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null) },
                colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.primaryContainer),
            )
        }
        if (section == null) {
            items(sections, key = { it.first }, contentType = { "setting" }) { (title, icon, subtitle) ->
                ListItem(
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 3.dp)
                        .clip(RoundedCornerShape(18.dp)).clickable { section = title },
                    colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                    headlineContent = { Text(title, fontWeight = FontWeight.SemiBold) },
                    supportingContent = { Text(subtitle) },
                    leadingContent = {
                        Surface(shape = RoundedCornerShape(14.dp), color = MaterialTheme.colorScheme.primaryContainer) {
                            Icon(icon, null, Modifier.padding(10.dp).size(22.dp))
                        }
                    },
                    trailingContent = { Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null) },
                )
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
                                if (auth.step == AuthStep.READY || auth.step == AuthStep.UNSUPPORTED ||
                                    auth.step == AuthStep.EMAIL_CODE || auth.step == AuthStep.CODE ||
                                    auth.step == AuthStep.SETUP_REQUIRED && !auth.detail.startsWith("Add your Telegram API")) {
                                    Text(auth.detail, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                                if (auth.step == AuthStep.STARTING || auth.step == AuthStep.CLOSING) LinearProgressIndicator(Modifier.fillMaxWidth())
                                if (auth.step == AuthStep.SETUP_REQUIRED) TelegramApiSetup(vm::configureTelegramApi)
                                if (auth.step in setOf(AuthStep.PHONE, AuthStep.CODE, AuthStep.PASSWORD, AuthStep.EMAIL, AuthStep.EMAIL_CODE)) AuthenticationInput(auth, busy, vm::authenticate)
                                if (auth.step == AuthStep.CLOSED) Button(onClick = vm::connect, enabled = !busy) { Text("Connect Telegram") }
                                if (auth.step == AuthStep.READY) TextButton(onClick = { logout = true }, enabled = !busy) { Text("Sign out") }
                                else if (auth.step !in setOf(AuthStep.SETUP_REQUIRED, AuthStep.CLOSED, AuthStep.STARTING, AuthStep.CLOSING)) TextButton(onClick = vm::cancelLogin, enabled = !busy) { Text("Cancel connection") }
                            }
                        }
                    }
                }
                "Private Storage" -> item {
                    Column(Modifier.padding(horizontal = 20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        if (auth.step != AuthStep.READY || auth.accountId == 0L) {
                            Button(onClick = { section = "Account" }) { Text("Connect Telegram") }
                        } else {
                            if (destination != null) {
                                Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)) {
                                    ListItem(
                                        headlineContent = { Text(destination.title, fontWeight = FontWeight.SemiBold) },
                                        supportingContent = { Text(if (index == null) "Sync to finish setup" else "Private storage") },
                                        leadingContent = { Icon(Icons.Default.Lock, null, tint = MaterialTheme.colorScheme.primary) },
                                        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                                    )
                                    TextButton(onClick = vm::rebuild, enabled = !busy, modifier = Modifier.padding(horizontal = 8.dp)) {
                                        Icon(Icons.Default.Sync, null); Spacer(Modifier.width(8.dp)); Text("Sync library")
                                    }
                                }
                                if (prefs.setupPending && index != null) {
                                    Button(onClick = { onSetupFinished(false) }, enabled = !busy, modifier = Modifier.fillMaxWidth()) { Text("Open photos") }
                                    OutlinedButton(onClick = { onSetupFinished(true) }, enabled = !busy, modifier = Modifier.fillMaxWidth()) { Text("Set up automatic backup") }
                                }
                            }
                            val options = candidates.filter { it.id != destination?.id }
                            if (options.isNotEmpty()) Text("Choose your storage", style = MaterialTheme.typography.titleMedium)
                            options.forEach { candidate ->
                                OutlinedButton(onClick = { selection = candidate }, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
                                    Icon(Icons.Default.CloudQueue, null)
                                    Spacer(Modifier.width(10.dp))
                                    Text(candidate.title)
                                }
                            }
                            if (destination == null && options.isEmpty()) Button(onClick = { name = ""; create = true },
                                enabled = !busy, modifier = Modifier.fillMaxWidth()) { Text("Create private storage") }
                            TextButton(onClick = { search = !search }, modifier = Modifier.fillMaxWidth()) {
                                Icon(Icons.Default.Search, null)
                                Spacer(Modifier.width(8.dp))
                                Text(if (search) "Close search" else "Find existing storage")
                            }
                            if (search) {
                                OutlinedTextField(query, { query = it.take(100) }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                                    label = { Text("Private channel name") }, placeholder = { Text("TeleVault") })
                                Button(onClick = { vm.searchStorage(query) }, enabled = !busy, modifier = Modifier.fillMaxWidth()) { Text("Search Telegram") }
                            }
                        }
                    }
                }
                "Library backup" -> item {
                    when {
                        auth.step != AuthStep.READY -> Button(onClick = { section = "Account" }, modifier = Modifier.padding(16.dp)) { Text("Connect Telegram") }
                        destination == null -> Button(onClick = { section = "Private Storage" }, modifier = Modifier.padding(16.dp)) { Text("Choose storage") }
                        index == null -> Button(onClick = vm::rebuild, enabled = !busy, modifier = Modifier.padding(16.dp)) { Text("Sync library") }
                        else -> key(auth.accountId, destination.id) { LibraryBackupPanel(vm, auth.accountId, destination.id, busy) }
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
                                "People uses OpenCV YuNet (MIT) and SFace (Apache 2.0), pinned to OpenCV Zoo commit 47534e27c9851bb1128ccc0102f1145e27f23f98. Models are downloaded only after consent and checked against their published Git LFS SHA-256 hashes. Inference runs locally using Microsoft ONNX Runtime 1.23.2 (MIT). Photos, face features, names, and groups are not sent to a recognition service. Optional encrypted library copies include names, groups and face patterns. Restoring requires your recovery passphrase.\n\nSources: https://github.com/opencv/opencv_zoo and https://github.com/microsoft/onnxruntime\n\n" +
                                    listOf("face_detection_yunet", "face_recognition_sface", "onnxruntime").joinToString("\n\n") { name ->
                                        context.assets.open("people-licenses/$name.txt").bufferedReader().use { it.readText() }
                                    }
                            }
                        }
                    } }
                    item { ListItem(headlineContent = { Text("TeleVault ${BuildConfig.VERSION_NAME}") }, supportingContent = { Text("Private file storage using your Telegram account") }, leadingContent = { Icon(Icons.Default.CloudQueue, null) }) }
                    item { ListItem(headlineContent = { Text("Developer") }, supportingContent = { Text("Allen Joseph") }, leadingContent = { Icon(Icons.Default.Person, null) }) }
                    item { SettingsLink("Privacy & storage limits", Icons.Default.PrivacyTip) { info = "TeleVault is an independent third-party app, not affiliated with Telegram. Selected files are uploaded directly through your own Telegram account to your approved private channel. Authentication stays in app-private TDLib storage; TeleVault has no separate server, ads, or analytics. Telegram cloud storage is not end-to-end encrypted. Telegram's terms, quotas, API restrictions, and account limits apply. This version uses a conservative 2 GB file limit. Keep an independent backup of important files. Permissions are requested only for browsing your device library; the photo picker needs no broad library access. Uninstalling removes local preferences and session data; recover files by choosing your original channel and syncing your library." } }
                    item { SettingsLink("Open-source acknowledgements", Icons.Default.Code) { info = "TDLib — Boost Software License 1.0 (Telegram). Kotlin, AndroidX, Jetpack Compose, Material 3, Room, DataStore, WorkManager, Hilt — Apache License 2.0. Coil — Apache License 2.0. Official TDLib source and license are recorded in docs/tdlib." } }
                }
            }
        }
    }
    selection?.let { candidate ->
        AlertDialog(onDismissRequest = { selection = null }, title = { Text("Use ${candidate.title}?") },
            text = { Text(if (destination == null) "Sync photos and files from this private channel."
                else "Switching storage turns off automatic media backup for your previous vault.") },
            confirmButton = { Button(enabled = !busy, onClick = { selection = null; search = false; vm.select(candidate.id) }) { Text("Use storage") } },
            dismissButton = { TextButton(onClick = { selection = null }) { Text("Cancel") } })
    }
    if (create) AlertDialog(onDismissRequest = { create = false }, title = { Text("Create private storage") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(name, { name = it.take(80).filterNot(Char::isISOControl) }, singleLine = true,
                    label = { Text("Storage name") }, placeholder = { Text("TeleVault") })
                Text("A private Telegram channel named ${com.allen.televault.data.repository.storageTitle(name)} will be created. Keep yourself as the only member.")
            }
        },
        confirmButton = { Button(enabled = !busy, onClick = { create = false; vm.createDestination(name) }) { Text("Create") } },
        dismissButton = { TextButton(onClick = { create = false }) { Text("Cancel") } })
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
        Text("Get these once from Telegram to connect this device.",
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
            modifier = Modifier.fillMaxWidth()) { Text("Connect Telegram") }
        Text("Your credentials stay encrypted on this device.",
            style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}


@Composable
private fun AuthenticationInput(auth: AuthState, busy: Boolean, submit: (String) -> Unit) {
    // Never save passwords or codes into SavedStateHandle, rememberSaveable, or preferences.
    var value by remember(auth.step) { mutableStateOf("") }
    val password = auth.step == AuthStep.PASSWORD
    val code = auth.step == AuthStep.CODE || auth.step == AuthStep.EMAIL_CODE
    var numeric by remember(auth.step) { mutableStateOf(true) }
    var reveal by remember(auth.step) { mutableStateOf(false) }
    val keyboard = androidx.compose.ui.platform.LocalSoftwareKeyboardController.current
    val label = when (auth.step) {
        AuthStep.PHONE -> "Phone number with country code"
        AuthStep.PASSWORD -> "Two-step verification password"
        AuthStep.EMAIL -> "Email address"
        else -> "Verification code"
    }
    fun send() {
        if (busy || value.isBlank()) return
        val input = when {
            password -> value
            auth.step == AuthStep.PHONE -> value.filterNot { it.isWhitespace() || it in "()-" }
            code && numeric -> value.trim().replace(" ", "")
            else -> value.trim()
        }
        value = ""
        reveal = false
        keyboard?.hide()
        submit(input)
    }
    OutlinedTextField(value, { value = it }, singleLine = true, enabled = !busy, label = { Text(label) },
        placeholder = if (auth.step == AuthStep.PHONE) { { Text("+91 98765 43210") } } else null,
        shape = RoundedCornerShape(16.dp),
        textStyle = if (code) MaterialTheme.typography.titleLarge.copy(letterSpacing = 4.sp) else MaterialTheme.typography.bodyLarge,
        visualTransformation = if (password && !reveal) PasswordVisualTransformation() else VisualTransformation.None,
        trailingIcon = if (password) { {
            IconButton(onClick = { reveal = !reveal }) {
                Icon(if (reveal) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                    if (reveal) "Hide password" else "Show password")
            }
        } } else if (code) { {
            TextButton(onClick = { numeric = !numeric }) { Text(if (numeric) "ABC" else "123") }
        } } else null,
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done, autoCorrectEnabled = false, keyboardType = when (auth.step) {
            AuthStep.PHONE -> KeyboardType.Phone
            AuthStep.PASSWORD -> KeyboardType.Password
            AuthStep.EMAIL -> KeyboardType.Email
            AuthStep.CODE, AuthStep.EMAIL_CODE -> if (numeric) KeyboardType.NumberPassword else KeyboardType.Ascii
            else -> KeyboardType.Ascii
        }),
        keyboardActions = androidx.compose.foundation.text.KeyboardActions(onDone = { send() }),
        modifier = Modifier.fillMaxWidth())
    Button(onClick = { send() }, enabled = !busy && value.isNotBlank(), modifier = Modifier.fillMaxWidth().heightIn(min = 50.dp)) {
        Text(if (code) "Verify code" else if (password) "Sign in" else "Continue")
    }
}
@Composable private fun SectionLabel(title: String) { Text(title, Modifier.padding(start = 20.dp, top = 24.dp, bottom = 10.dp), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold) }
@Composable
private fun SettingToggle(title: String, description: String, checked: Boolean, change: (Boolean) -> Unit, busy: Boolean) {
    ListItem(
        modifier = Modifier.toggleable(checked, enabled = !busy, role = Role.Switch, onValueChange = change),
        headlineContent = { Text(title) },
        supportingContent = { Text(description) },
        trailingContent = { Switch(checked, onCheckedChange = null, enabled = !busy) },
    )
}
@Composable private fun SettingsLink(title: String, icon: ImageVector, action: () -> Unit) { ListItem(modifier = Modifier.clickable(onClick = action), headlineContent = { Text(title) }, leadingContent = { Icon(icon, null) }, trailingContent = { Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null) }) }
private fun toggle(values: Set<String>, key: String) = if (key in values) values - key else values + key
private fun date(value: Long) = SimpleDateFormat("d MMM yyyy", Locale.getDefault()).format(Date(value))
private fun month(value: Long) = SimpleDateFormat("MMMM yyyy", Locale.getDefault()).format(Date(value))
private fun fileIcon(mime: String): ImageVector = when { mime.startsWith("image/") -> Icons.Default.Image; mime.startsWith("video/") -> Icons.Default.Videocam; mime.startsWith("audio/") -> Icons.Default.AudioFile; mime == "application/pdf" -> Icons.Default.PictureAsPdf; mime.contains("zip") -> Icons.Default.FolderZip; else -> Icons.AutoMirrored.Filled.InsertDriveFile }
