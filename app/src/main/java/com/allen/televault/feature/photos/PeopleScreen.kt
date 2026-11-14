package com.allen.televault.feature.photos

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import coil3.request.ImageRequest
import coil3.request.CachePolicy
import com.allen.televault.data.local.FaceSampleEntity
import com.allen.televault.domain.people.PeoplePolicy
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import com.allen.televault.data.local.PersonEntity
import com.allen.televault.feature.home.VaultViewModel

@Composable
internal fun PeopleScreen(vm: VaultViewModel, library: List<GalleryItem>, onBack: () -> Unit, onPhoto: (GalleryItem) -> Unit, onConnect: () -> Unit) {
    val auth by vm.auth.collectAsStateWithLifecycle()
    val destination by vm.destination.collectAsStateWithLifecycle()
    val snapshot by vm.people.collectAsStateWithLifecycle()
    val activity by vm.peopleProgress.collectAsStateWithLifecycle()
    val review by vm.peopleReview.collectAsStateWithLifecycle()
    val busy by vm.busy.collectAsStateWithLifecycle()
    val current = snapshot.account == auth.accountId && snapshot.chat == destination?.id
    val running = activity.running && activity.account == auth.accountId && activity.chat == destination?.id
    val images = remember(library) { library.filter { !it.isVideo } }
    val byKey = remember(images) { buildMap { images.forEach { item ->
        put(item.key, item); item.cloud?.key?.let { put(it, item) }; item.deviceUri?.let { put(it, item) }
    } } }
    var includeCloud by rememberSaveable { mutableStateOf(true) }
    val gridStates = rememberSaveableStateHolder()
    val faces = remember(snapshot.faces, byKey, current) { if (current) snapshot.faces.filter { it.mediaKey in byKey } else emptyList() }
    val facesByGroup = remember(faces) { faces.groupBy { it.personId } }
    val covers = remember(facesByGroup) { facesByGroup.mapValues { (_, samples) ->
        samples.maxBy { it.width * it.height }
    } }
    val photoCounts = remember(facesByGroup, byKey) { facesByGroup.mapValues { (_, samples) -> samples.mapNotNull { byKey[it.mediaKey]?.key }.distinct().size } }
    val groups = remember(snapshot.people, photoCounts, current) { if (current)
        PeoplePolicy.order(snapshot.people.filter { it.id in photoCounts }, { it.name }, { photoCounts[it.id] ?: 0 }, { it.id }) else emptyList() }
    LaunchedEffect(current, snapshot.faces, running, byKey) {
        if (current && !running) vm.reviewPeople(byKey.keys)
    }
    var selected by rememberSaveable(auth.accountId, destination?.id) { mutableStateOf<String?>(null) }
    var consent by remember { mutableStateOf(false) }
    var forget by remember { mutableStateOf(false) }
    var rename by remember { mutableStateOf<PersonEntity?>(null) }
    var name by remember { mutableStateOf("") }
    var merge by remember { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }
    val person = groups.firstOrNull { it.id == selected }
    val displayedFaces = remember(facesByGroup, person?.id, byKey, covers, groups) {
        if (person == null) groups.mapNotNull { covers[it.id] }
        else facesByGroup[person.id].orEmpty().distinctBy { byKey[it.mediaKey]?.key }
    }
    DisposableEffect(Unit) { onDispose { vm.thumbnailWindow("people", emptyList()) } }
    BackHandler { if (selected != null) selected = null else onBack() }
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { if (selected != null) selected = null else onBack() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back from People") }
            Text(person?.name?.ifBlank { "Unnamed person" } ?: "People", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
            if (person == null && current && snapshot.enabled) Box {
                IconButton(onClick = { menu = true }) { Icon(Icons.Default.MoreVert, "People options") }
                DropdownMenu(menu, onDismissRequest = { menu = false }) {
                    DropdownMenuItem(text = { Text(if (snapshot.paused) "Resume grouping" else "Pause grouping") },
                        onClick = { menu = false; vm.pausePeople(!snapshot.paused) }, enabled = !busy)
                    DropdownMenuItem(text = { Text("Analysis options") }, onClick = {
                        menu = false; includeCloud = snapshot.includeCloud; consent = true
                    }, enabled = !busy)
                    DropdownMenuItem(text = { Text("Forget People") }, onClick = { menu = false; forget = true }, enabled = !busy)
                }
            }
            if (person != null) {
                IconButton(onClick = { rename = person; name = person.name }, enabled = !running && !busy) { Icon(Icons.Default.Edit, "Name this person") }
                IconButton(onClick = { merge = true }, enabled = !running && !busy && groups.size > 1) { Icon(Icons.Default.Merge, "Merge duplicate groups") }
            }
        }
        if (person == null) {
            if (auth.accountId == 0L || destination == null) Button(onClick = onConnect, modifier = Modifier.padding(16.dp)) { Text("Choose storage") }
            else if (current && !snapshot.enabled) Button(onClick = { consent = true }, modifier = Modifier.padding(16.dp), enabled = images.isNotEmpty() && !busy) { Text("Set up People") }
            if (running) LinearProgressIndicator(Modifier.fillMaxWidth())
            val candidate = review?.takeIf { it.first.accountId == auth.accountId && it.first.chatId == destination?.id &&
                it.first.personId in groups.map { group -> group.id } && it.second.personId in groups.map { group -> group.id } }
            if (candidate != null && !running) Surface(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), shape = RoundedCornerShape(20.dp), color = MaterialTheme.colorScheme.surfaceContainerLow) {
                Column(Modifier.padding(16.dp)) {
                    Text("Are these two the same person?", style = MaterialTheme.typography.titleSmall)
                    Row(Modifier.padding(vertical = 12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        PeopleImage(vm, byKey[candidate.first.mediaKey], candidate.first, Modifier.weight(1f).aspectRatio(1f))
                        PeopleImage(vm, byKey[candidate.second.mediaKey], candidate.second, Modifier.weight(1f).aspectRatio(1f))
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TextButton(onClick = { vm.answerPeopleReview(true) }, enabled = !busy) { Text("Same") }
                        TextButton(onClick = { vm.answerPeopleReview(false) }, enabled = !busy) { Text("Different") }
                    }
                }
            }
        }
        if (displayedFaces.isNotEmpty()) {
            gridStates.SaveableStateProvider(person?.id?.let { "person:$it" } ?: "overview") {
                val grid = rememberLazyGridState()
                LaunchedEffect(displayedFaces, byKey, grid) {
                    snapshotFlow { grid.layoutInfo.visibleItemsInfo.map { it.index } }.collect { indices ->
                        val visible = indices.mapNotNull { displayedFaces.getOrNull(it) }.mapNotNull { byKey[it.mediaKey] }
                        vm.thumbnailWindow("people", visible.filter { it.deviceUri == null }.mapNotNull { it.cloud })
                    }
                }
                LazyVerticalGrid(state = grid, columns = if (person == null) GridCells.Fixed(3) else GridCells.Adaptive(150.dp), modifier = Modifier.weight(1f), contentPadding = PaddingValues(16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    if (person == null) {
                        items(groups, key = { it.id }) { group ->
                            Surface(onClick = { selected = group.id }, shape = RoundedCornerShape(20.dp), color = MaterialTheme.colorScheme.surfaceContainerLow) {
                                Column {
                                    PeopleImage(vm, covers[group.id]?.let { byKey[it.mediaKey] }, covers[group.id], Modifier.fillMaxWidth().aspectRatio(1f))
                                    Text(group.name.ifBlank { "Unnamed person" }, Modifier.padding(start = 8.dp, end = 8.dp, top = 8.dp), style = MaterialTheme.typography.titleSmall, minLines = 2, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                    Text("${photoCounts[group.id] ?: 0} photos", Modifier.padding(8.dp), style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                            }
                        }
                    } else {
                        items(displayedFaces, key = { it.id }) { face ->
                            val photo = byKey.getValue(face.mediaKey)
                            Surface(shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surfaceContainerLow) {
                                Column {
                                    PeopleImage(vm, photo, null, Modifier.fillMaxWidth().aspectRatio(1f).clickable { onPhoto(photo) })
                                    TextButton(onClick = { vm.separateFace(face.id) }, enabled = !running && !busy) { Text("Different person") }
                                }
                            }
                        }
                    }
                }
            }
        } else if (current && !running) {
            Text(if (images.isEmpty()) "No photos yet" else "No people yet", Modifier.padding(24.dp))
        }
    }
    if (consent) AlertDialog(onDismissRequest = { consent = false }, title = { Text("Find people in your photos?") }, text = {
        Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState())) {
            Text("Group people automatically on this device. Recognition models download once (about 37 MB). Face data stays here. You can correct a match or forget the index at any time.")
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(includeCloud, { includeCloud = it })
                Text("Include cloud-only photos (${images.count { it.deviceUri == null && it.cloud != null }})")
            }
            Text("Cloud-only photos use temporary verified downloads and may use substantial data. Background checks follow your Wi-Fi and charging settings.")
            if (current && snapshot.paused) Text("Grouping is paused.", Modifier.padding(top = 12.dp))
            if (activity.account == auth.accountId && activity.chat == destination?.id && activity.stage.isNotBlank())
                Text(activity.stage, Modifier.padding(top = 12.dp), style = MaterialTheme.typography.bodySmall)

        }
    }, confirmButton = { TextButton(onClick = {
        consent = false
        vm.enablePeople(includeCloud)
    }) { Text(if (snapshot.enabled) "Save & resume" else "Enable automatic grouping") } }, dismissButton = { TextButton(onClick = { consent = false }) { Text("Not now") } })
    if (forget) AlertDialog(onDismissRequest = { forget = false }, title = { Text("Forget the People index?") }, text = { Text("Stop analysis and remove face features, names, and groups for this account and storage on this device. Original photos and cloud files stay unchanged.") }, confirmButton = { TextButton(onClick = { forget = false; selected = null; vm.forgetPeople() }) { Text("Forget index") } }, dismissButton = { TextButton(onClick = { forget = false }) { Text("Cancel") } })
    rename?.let { target -> AlertDialog(onDismissRequest = { rename = null }, title = { Text("Name this person") }, text = { OutlinedTextField(name, { name = it }, singleLine = true, label = { Text("Name (optional)") }) }, confirmButton = { TextButton(onClick = { vm.renamePerson(target.id, name); rename = null }, enabled = name.length <= 80) { Text("Save") } }, dismissButton = { TextButton(onClick = { rename = null }) { Text("Cancel") } }) }
    if (merge && person != null) AlertDialog(onDismissRequest = { merge = false }, title = { Text("Same person in another group?") }, text = {
        Column(Modifier.heightIn(max = 400.dp).verticalScroll(rememberScrollState())) {
            Text("Choose the group to keep, including its name.")
            groups.filter { it.id != person.id }.forEach { target -> TextButton(onClick = { vm.mergePeople(person.id, target.id); selected = target.id; merge = false }) { Text(target.name.ifBlank { "Unnamed person · ${groups.indexOf(target) + 1}" }) } }
        }
    }, confirmButton = { TextButton(onClick = { merge = false }) { Text("Cancel") } })
}

@Composable
private fun PeopleImage(vm: VaultViewModel, photo: GalleryItem?, face: FaceSampleEntity?, modifier: Modifier) {
    val flow = remember(photo?.cloud?.key) { photo?.cloud?.let { vm.thumbnailState(it.key) } }
    val state = flow?.collectAsStateWithLifecycle()?.value
    val coverFlow = remember(face?.id, face?.accountId, face?.chatId, photo?.deviceUri) {
        face?.let { vm.peopleCover(it, photo?.deviceUri) }
    }
    val cover = coverFlow?.collectAsStateWithLifecycle(initialValue = null)?.value
    val context = LocalContext.current
    val model = remember(cover, photo?.deviceUri, state?.path, face?.id) {
        ImageRequest.Builder(context).data(cover ?: photo?.deviceUri ?: state?.path).apply {
            if (cover != null && face != null) {
                memoryCacheKey("people-cover-v1:${face.accountId}:${face.chatId}:${face.id}:${cover.contentHashCode()}")
                diskCachePolicy(CachePolicy.DISABLED)
            }
            // The fallback is a whole image: preserve detail before the face transform is applied.
            size(if (cover != null || face == null) 512 else 2048)
        }.build()
    }
    Box(modifier.clip(RoundedCornerShape(16.dp)), contentAlignment = Alignment.Center) {
        Icon(Icons.Default.Face, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        AsyncImage(model, photo?.name, Modifier.fillMaxSize().graphicsLayer {
            if (cover == null && face != null && face.width > 0f && face.height > 0f) {
                scaleX = 1f / face.width; scaleY = 1f / face.height
                translationX = (0.5f - face.x - face.width / 2f) * size.width / face.width
                translationY = (0.5f - face.y - face.height / 2f) * size.height / face.height
            }
        }, contentScale = if (face != null && cover == null) ContentScale.FillBounds else ContentScale.Crop)
    }
}
