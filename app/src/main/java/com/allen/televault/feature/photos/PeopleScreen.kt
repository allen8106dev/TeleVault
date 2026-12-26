package com.allen.televault.feature.photos

import com.allen.televault.core.common.settledViewports

import com.allen.televault.core.common.pageEntrance
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.text.font.FontWeight
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.distinctUntilChanged
import com.allen.televault.core.common.InteractiveWorkBudget
import com.allen.televault.core.common.TrackScrolling
import coil3.compose.AsyncImage
import com.allen.televault.data.local.PersonEntity
import com.allen.televault.feature.home.VaultViewModel

@Composable
internal fun PeopleScreen(vm: VaultViewModel, library: List<GalleryItem>, onBack: () -> Unit, onPhoto: (List<GalleryItem>, Int) -> Unit, onConnect: () -> Unit, initialPersonId: String? = null) {
    val auth by vm.auth.collectAsStateWithLifecycle()
    val destination by vm.destination.collectAsStateWithLifecycle()
    val snapshot by vm.people.collectAsStateWithLifecycle()
    val runningFlow = remember(auth.accountId, destination?.id) { vm.peopleProgress.map { it.running && it.account == auth.accountId && it.chat == destination?.id }.distinctUntilChanged() }
    val running by runningFlow.collectAsStateWithLifecycle(false)
    val review by vm.peopleReview.collectAsStateWithLifecycle()
    val reviewError by vm.peopleReviewError.collectAsStateWithLifecycle()
    val busy by vm.busy.collectAsStateWithLifecycle()
    val current = snapshot.account == auth.accountId && snapshot.chat == destination?.id
    val presentation by produceState(PeoplePresentation(), snapshot, library, current) {
        if (!current) { value = PeoplePresentation(); return@produceState }
        val next = withContext(Dispatchers.Default) { PeoplePresentation.build(snapshot, library) }
        if (value.account == next.account && value.chat == next.chat) InteractiveWorkBudget.shared.awaitIdle()
        value = next
    }
    val data = if (current && presentation.account == auth.accountId && presentation.chat == destination?.id) presentation else PeoplePresentation()
    val images = data.images
    val byKey = data.byKey
    val latestReviewKeys by rememberUpdatedState(byKey.keys)
    val gridStates = rememberSaveableStateHolder()
    val covers = data.covers
    val photoCounts = data.counts
    val groups = data.groups
    var search by rememberSaveable(auth.accountId, destination?.id) { mutableStateOf("") }
    val matchingGroups = remember(groups, search) {
        groups.filter { it.name.ifBlank { "Unnamed person" }.contains(search.trim(), ignoreCase = true) }
    }
    var includeCloud by rememberSaveable { mutableStateOf(true) }
    LaunchedEffect(current, snapshot.pendingReview, snapshot.faces, snapshot.enabled, snapshot.paused, byKey) {
        if (current) {
            kotlinx.coroutines.delay(350)
            InteractiveWorkBudget.shared.awaitIdle()
            vm.reviewPeople(latestReviewKeys)
        }
    }
    var reviewClock by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(current, snapshot.reviewResumeAt) {
        reviewClock = System.currentTimeMillis()
        if (current && snapshot.reviewResumeAt > reviewClock) {
            kotlinx.coroutines.delay(snapshot.reviewResumeAt - reviewClock)
            reviewClock = System.currentTimeMillis()
            vm.reviewPeople(latestReviewKeys)
        }
    }
    androidx.lifecycle.compose.LifecycleEventEffect(androidx.lifecycle.Lifecycle.Event.ON_RESUME) {
        reviewClock = System.currentTimeMillis()
        if (current) vm.reviewPeople(latestReviewKeys)
    }
    var selected by rememberSaveable(auth.accountId, destination?.id, initialPersonId) { mutableStateOf(initialPersonId) }
    var zoomMode by rememberSaveable(auth.accountId, destination?.id, selected) { mutableIntStateOf(1) }
    LaunchedEffect(initialPersonId) { selected = initialPersonId }
    var showProgress by rememberSaveable { mutableStateOf(false) }
    var consent by remember { mutableStateOf(false) }
    var forget by remember { mutableStateOf(false) }
    var rename by remember { mutableStateOf<PersonEntity?>(null) }
    var name by remember { mutableStateOf("") }
    var merge by remember { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }
    val person = groups.firstOrNull { it.id == selected }
    val personViewerItems = remember(person?.id, data.photos, byKey) {
        person?.let { selected -> data.photos[selected.id].orEmpty().mapNotNull { byKey[it.mediaKey] } }.orEmpty()
    }
    val displayedFaces = if (person == null) data.overview else data.photos[person.id].orEmpty()
    DisposableEffect(Unit) { onDispose { vm.stopPeopleReview(); vm.thumbnailWindow("people", emptyList()) } }
    BackHandler { if (selected != null) selected = null else onBack() }
    Column(Modifier.fillMaxSize().pageEntrance(selected)) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { if (selected != null) selected = null else onBack() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back from People") }
            Text(person?.name?.ifBlank { "Unnamed person" } ?: "People", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
            PeopleProgressButton(vm, auth.accountId, destination?.id, onClick = { showProgress = true })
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
                IconButton(onClick = { rename = person; name = person.name }, enabled = !busy) { Icon(Icons.Default.Edit, "Name this person") }
                IconButton(onClick = { merge = true }, enabled = !busy && groups.size > 1) { Icon(Icons.Default.Merge, "Merge duplicate groups") }
            }
        }
        if (person == null) {
            OutlinedTextField(search, { search = it }, singleLine = true,
                placeholder = { Text("Search people") }, leadingIcon = { Icon(Icons.Default.Search, null) },
                trailingIcon = { if (search.isNotEmpty()) IconButton(onClick = { search = "" }) { Icon(Icons.Default.Close, "Clear search") } },
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp))
            if (auth.accountId == 0L || destination == null) Button(onClick = onConnect, modifier = Modifier.padding(16.dp)) { Text("Choose storage") }
            else if (current && !snapshot.enabled) Button(onClick = { consent = true }, modifier = Modifier.padding(16.dp), enabled = images.isNotEmpty() && !busy) { Text("Set up People") }
            val reviewsPaused = current && snapshot.reviewResumeAt > reviewClock
            if (reviewError != null && !reviewsPaused) Row(Modifier.padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(reviewError.orEmpty(), Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                TextButton(onClick = { vm.reviewPeople(byKey.keys) }) { Text("Try again") }
            }
            val candidate = review?.takeIf { !reviewsPaused && it.first.mediaKey in byKey && it.second.mediaKey in byKey && it.first.accountId == auth.accountId && it.first.chatId == destination?.id &&
                it.first.personId in data.groupIds && it.second.personId in data.groupIds }
            if (candidate != null) Surface(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), shape = RoundedCornerShape(20.dp), color = MaterialTheme.colorScheme.surfaceContainerLow) {
                Column(Modifier.padding(16.dp)) {
                    Text("Are these two the same person?", style = MaterialTheme.typography.titleSmall)
                    Text("Answer or skip to see the next uncertain match. Skipped pairs can return after 24 hours.", style = MaterialTheme.typography.bodySmall)
                    Row(Modifier.padding(vertical = 12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        PeopleImage(vm, byKey[candidate.first.mediaKey], candidate.first, Modifier.weight(1f).aspectRatio(1f))
                        PeopleImage(vm, byKey[candidate.second.mediaKey], candidate.second, Modifier.weight(1f).aspectRatio(1f))
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TextButton(onClick = { vm.answerPeopleReview(true) }, enabled = !busy) { Text("Same") }
                        TextButton(onClick = { vm.answerPeopleReview(false) }, enabled = !busy) { Text("Different") }
                        TextButton(onClick = vm::skipPeopleReview, enabled = !busy) { Text("Skip") }
                    }
                    TextButton(onClick = vm::deferPeopleReview, enabled = !busy) { Text("Maybe later · 24 hours") }
                }
            }
        }
        if (displayedFaces.isNotEmpty()) {
            gridStates.SaveableStateProvider(person?.id?.let { "person:$it" } ?: "overview") {
                val grid = rememberLazyGridState()
                val facesById = remember(displayedFaces) { displayedFaces.associateBy { it.id } }
                LaunchedEffect(displayedFaces, byKey, covers, person?.id, grid) {
                    grid.settledViewports().collect {
                        val keys = peopleVisibleMediaKeys(grid.layoutInfo.visibleItemsInfo.map { it.key }, person != null, covers, facesById)
                        val visible = keys.mapNotNull(byKey::get)
                        val files = visible.filter { it.deviceUri == null }.mapNotNull { it.cloud }
                        vm.thumbnailWindow("people", files, files.mapTo(hashSetOf()) { it.key })
                    }
                }
                PhotosTimelineGrid(
                    state = grid,
                    modifier = Modifier.weight(1f),
                    gridModifier = Modifier.photoGridPinch(zoomMode, { zoomMode = it }),
                    columns = GridCells.Fixed(PhotoBrowsePolicy.columns(zoomMode)),
                    contentPadding = PaddingValues(16.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    if (person == null) {
                        if (matchingGroups.isEmpty()) item(span = { GridItemSpan(maxLineSpan) }) { Text("No matching people", Modifier.padding(16.dp)) }
                        items(matchingGroups, key = { it.id }, contentType = { "person" }) { group ->
                            Surface(onClick = { selected = group.id }, shape = RoundedCornerShape(20.dp), color = MaterialTheme.colorScheme.surfaceContainerLow) {
                                Column {
                                    PeopleImage(vm, covers[group.id]?.let { byKey[it.mediaKey] }, covers[group.id], Modifier.fillMaxWidth().aspectRatio(1f))
                                    Text(group.name.ifBlank { "Unnamed person" }, Modifier.padding(start = 8.dp, end = 8.dp, top = 8.dp), style = MaterialTheme.typography.titleSmall, minLines = 2, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                    Text("${photoCounts[group.id] ?: 0} photos", Modifier.padding(8.dp), style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                            }
                        }
                    } else {
                        val datedFaces = data.sections[person.id].orEmpty()
                        datedFaces.forEach { (month, faces) ->
                            if (zoomMode == 0) item(key = "people-month:$month", span = { GridItemSpan(maxLineSpan) }, contentType = "month-header") {
                                Text(month, Modifier.fillMaxWidth().padding(start = 4.dp, top = 8.dp, bottom = 4.dp),
                                    style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                            }
                            items(faces, key = { it.id }, contentType = { "person-photo" }) { face ->
                                val photo = byKey.getValue(face.mediaKey)
                                Surface(shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surfaceContainerLow) {
                                    Column {
                                        PeopleImage(vm, photo, null, Modifier.fillMaxWidth().aspectRatio(1f).clickable {
                                            val index = personViewerItems.indexOfFirst { it.key == photo.key }.coerceAtLeast(0)
                                            onPhoto(personViewerItems, index)
                                        })
                                        TextButton(onClick = { vm.separateFace(face.id) }, enabled = !busy) { Text("Different person") }
                                    }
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
    if (showProgress) PeopleProgressDialog(vm, onDismiss = { showProgress = false })
    if (consent) AlertDialog(onDismissRequest = { consent = false }, title = { Text("Find people in your photos?") }, text = {
        Column(Modifier.heightIn(max = 420.dp).verticalScroll(com.allen.televault.core.common.rememberTrackedScrollState())) {
            Text("Group people automatically on this device. Recognition models download once (about 37 MB). Face data stays here unless you save an encrypted library copy. You can correct a match or forget the index at any time.")
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(includeCloud, { includeCloud = it })
                Text("Include cloud-only photos (${images.count { it.deviceUri == null && it.cloud != null }})")
            }
            Text("Cloud-only photos use temporary verified downloads and may use substantial data. Background checks follow your Wi-Fi and charging settings.")
            if (current && snapshot.paused) Text("Grouping is paused.", Modifier.padding(top = 12.dp))
            PeopleAnalysisDetails(vm)

        }
    }, confirmButton = { TextButton(onClick = {
        consent = false
        vm.enablePeople(includeCloud)
    }) { Text(if (snapshot.enabled) "Save & resume" else "Enable automatic grouping") } }, dismissButton = { TextButton(onClick = { consent = false }) { Text("Not now") } })
    if (forget) AlertDialog(onDismissRequest = { forget = false }, title = { Text("Forget the People index?") }, text = { Text("Stop analysis and remove face features, names, and groups for this account and storage on this device. Original photos and cloud files stay unchanged.") }, confirmButton = { TextButton(onClick = { forget = false; selected = null; vm.forgetPeople() }) { Text("Forget index") } }, dismissButton = { TextButton(onClick = { forget = false }) { Text("Cancel") } })
    rename?.let { target -> AlertDialog(onDismissRequest = { rename = null }, title = { Text("Name this person") }, text = { OutlinedTextField(name, { name = it }, singleLine = true, label = { Text("Name (optional)") }) }, confirmButton = { TextButton(onClick = { vm.renamePerson(target.id, name); rename = null }, enabled = name.length <= 80) { Text("Save") } }, dismissButton = { TextButton(onClick = { rename = null }) { Text("Cancel") } }) }
    if (merge && person != null) AlertDialog(onDismissRequest = { merge = false }, title = { Text("Same person in another group?") }, text = {
        val mergeScroll = rememberLazyListState()
        TrackScrolling(mergeScroll)
        LazyColumn(state = mergeScroll, modifier = Modifier.heightIn(max = 400.dp)) {
            item { Text("Choose the group to keep, including its name.") }
            items(groups.filter { it.id != person.id }, key = { it.id }) { target ->
                Row(Modifier.fillMaxWidth().clickable(enabled = !busy) {
                    vm.mergePeople(person.id, target.id); selected = target.id; merge = false
                }.padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    val face = covers[target.id]
                    PeopleImage(vm, face?.let { byKey[it.mediaKey] }, face, Modifier.size(48.dp))
                    Column(Modifier.weight(1f)) {
                        Text(target.name.ifBlank { "Unnamed person" })
                        Text("${photoCounts[target.id] ?: 0} photos", style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }
    }, confirmButton = { TextButton(onClick = { merge = false }) { Text("Cancel") } })
}

/** Matching ticks invalidate only this button, leaving the photo grid's composition intact. */
@Composable
private fun PeopleProgressButton(vm: VaultViewModel, account: Long, chat: Long?, onClick: () -> Unit) {
    val percentFlow = remember(vm, account, chat) {
        vm.peopleMatchProgress.map { progress ->
            progress.takeIf { it.account == account && it.chat == chat }?.let {
                when {
                    it.indexGroups > 0 && it.preparedGroups < it.indexGroups -> PhotoBrowsePolicy.percent(it.preparedGroups, it.indexGroups)
                    it.windowGroups > 0 -> PhotoBrowsePolicy.percent(it.scoredGroups, it.windowGroups)
                    else -> PhotoBrowsePolicy.percent(it.checkedGroups, it.totalGroups)
                }
            }
        }.distinctUntilChanged()
    }
    val percent by percentFlow.collectAsStateWithLifecycle(initialValue = null)
    TextButton(onClick = onClick) {
        Icon(Icons.Default.Info, "People analysis progress", Modifier.size(20.dp))
        percent?.let { Text(" $it%", style = MaterialTheme.typography.labelSmall) }
    }
}

@Composable
internal fun PeopleImage(vm: VaultViewModel, photo: GalleryItem?, face: FaceSampleEntity?, modifier: Modifier) {
    val flow = remember(photo?.cloud?.key) { photo?.cloud?.let { vm.thumbnailState(it.key) } }
    val state = flow?.collectAsStateWithLifecycle()?.value
    val coverFlow = remember(face?.id, face?.accountId, face?.chatId, photo?.deviceUri) {
        face?.let { vm.peopleCover(it, photo?.deviceUri) }
    }
    val cover = coverFlow?.collectAsStateWithLifecycle(initialValue = null)?.value
    val context = LocalContext.current
    val thumbnail = galleryThumbnailModel(photo, photo?.deviceUri ?: state?.path)
    val model = remember(cover, thumbnail, photo?.deviceUri, state?.path, face?.id) {
        if (face == null) return@remember thumbnail
        ImageRequest.Builder(context).data(cover ?: photo?.deviceUri ?: state?.path).apply {
            if (cover != null) {
                memoryCacheKey("people-cover-v1:${face.accountId}:${face.chatId}:${face.id}:${cover.contentHashCode()}")
                diskCachePolicy(CachePolicy.DISABLED)
            }
            size(512)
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

@Composable
private fun PeopleAnalysisDetails(vm: VaultViewModel) {
    val activity by vm.peopleProgress.collectAsStateWithLifecycle()
    val auth by vm.auth.collectAsStateWithLifecycle()
    val destination by vm.destination.collectAsStateWithLifecycle()
    if (activity.account == auth.accountId && activity.chat == destination?.id && activity.stage.isNotBlank())
        Text(activity.stage, Modifier.padding(top = 12.dp), style = MaterialTheme.typography.bodySmall)
}
