package com.allen.televault.feature.settings

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.allen.televault.data.local.CloudFileEntity
import com.allen.televault.feature.home.VaultViewModel
import java.text.DateFormat
import java.util.Date

@Composable
internal fun LibraryBackupPanel(vm: VaultViewModel, account: Long, chat: Long, busy: Boolean) {
    val daily by vm.dailyLibrary.collectAsStateWithLifecycle()
    val all by vm.libraryCopies.collectAsStateWithLifecycle()
    val copies = remember(all, account, chat) { all.filter { it.accountId == account && it.chatId == chat } }
    var chosen by remember { mutableStateOf<CloudFileEntity?>(null) }
    var prompt by remember { mutableStateOf(false) }
    var showOlder by remember { mutableStateOf(false) }
    Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer)) {
            Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("Encrypted library copy", style = MaterialTheme.typography.titleMedium)
                Text("Save names, face patterns, groups, albums, folders and stars to your private Telegram storage. Photos and files need their own backup.")
                Button(onClick = { chosen = null; prompt = true }, enabled = !busy) {
                    Icon(Icons.Default.CloudUpload, null)
                    Spacer(Modifier.width(8.dp))
                    Text("Back up library")
                }
            }
        }
        if (daily) ListItem(headlineContent = { Text("Daily copies on unmetered networks") },
            trailingContent = { TextButton(onClick = { vm.stopLibraryCopies(account, chat) }, enabled = !busy) { Text("Turn off") } })
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Saved copies", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
            TextButton(onClick = vm::rebuild, enabled = !busy) { Text("Refresh") }
        }
        if (copies.isEmpty()) Text("No copies found in this storage.")
        val format = remember { DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT) }
        copies.take(if (showOlder) 30 else 3).forEach { file ->
            ListItem(
                headlineContent = { Text(format.format(Date(file.createdAt))) },
                leadingContent = { Icon(Icons.Default.Lock, null) },
                trailingContent = { TextButton(onClick = { chosen = file; prompt = true }, enabled = !busy) { Text("Restore") } },
            )
        }
        if (copies.size > 3) TextButton(onClick = { showOlder = !showOlder }) {
            Text(if (showOlder) "Show fewer" else "Older copies")
        }
    }
    if (prompt) {
        val file = chosen
        var repeatDaily by remember { mutableStateOf(daily) }
        var pass by remember { mutableStateOf("") }
        var confirmation by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { prompt = false },
            title = { Text(if (file == null) "Protect your library" else "Restore library?") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(if (file == null) "Keep this passphrase outside TeleVault. Without it, you cannot restore after reinstalling."
                        else "Adds missing groups and album items. Existing face assignments stay unchanged.")
                    OutlinedTextField(pass, { if (it.length <= 256) pass = it },
                        label = { Text("Recovery passphrase") }, singleLine = true,
                        supportingText = { Text("At least 12 characters") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                        visualTransformation = PasswordVisualTransformation())
                    if (file == null) Row(Modifier.heightIn(min = 48.dp).toggleable(repeatDaily, role = Role.Checkbox) { repeatDaily = it },
                        verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(repeatDaily, null)
                        Spacer(Modifier.width(10.dp))
                        Text("Back up changes daily on unmetered networks")
                    }
                    if (file == null) OutlinedTextField(confirmation, { confirmation = it.take(256) },
                        label = { Text("Repeat passphrase") }, singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                        visualTransformation = PasswordVisualTransformation())
                }
            },
            confirmButton = {
                Button(enabled = !busy && pass.trim().length >= 12 && (file != null || pass == confirmation),
                    onClick = {
                        if (file == null) vm.saveLibrary(account, chat, pass.toCharArray(), repeatDaily)
                        else vm.restoreLibrary(file, pass.toCharArray())
                        prompt = false
                    }) { Text(if (file == null) "Encrypt and queue" else "Restore") }
            },
            dismissButton = { TextButton(onClick = { prompt = false }) { Text("Cancel") } },
        )
    }
}
