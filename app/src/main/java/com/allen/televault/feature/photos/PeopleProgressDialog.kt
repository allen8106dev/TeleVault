package com.allen.televault.feature.photos

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.allen.televault.feature.home.VaultViewModel

@Composable
internal fun PeopleProgressDialog(vm: VaultViewModel, onDismiss: () -> Unit) {
    val stats by vm.peopleScanStats.collectAsStateWithLifecycle()
    val activity by vm.peopleProgress.collectAsStateWithLifecycle()
    val matching by vm.peopleMatchProgress.collectAsStateWithLifecycle()
    val checking by vm.peopleReviewLoading.collectAsStateWithLifecycle()
    val error by vm.peopleReviewError.collectAsStateWithLifecycle()
    val snapshot by vm.people.collectAsStateWithLifecycle()
    val auth by vm.auth.collectAsStateWithLifecycle()
    val destination by vm.destination.collectAsStateWithLifecycle()
    val scopedActivity = activity.takeIf { it.account == auth.accountId && it.chat == destination?.id }
    val scopedMatch = matching.takeIf { it.account == auth.accountId && it.chat == destination?.id }
    val scopedStats = stats.takeIf { it.account == auth.accountId && it.chat == destination?.id }
    val scanPercent = scopedStats?.percent
    val matchPercent = scopedMatch?.let { PhotoBrowsePolicy.percent(it.checkedGroups, it.totalGroups) }
    AlertDialog(onDismissRequest = onDismiss, title = { Text("People progress") }, text = {
        Column(Modifier.verticalScroll(com.allen.televault.core.common.rememberTrackedScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("Photo scanning", style = MaterialTheme.typography.titleSmall)
            if (scanPercent == null) Text("Discovering eligible photos. A total appears after the next analysis batch starts.")
            else {
                Text("${stats.completed} / ${stats.total} photos · $scanPercent%")
                LinearProgressIndicator(progress = { scanPercent / 100f }, modifier = Modifier.fillMaxWidth())
                Text("${stats.total - stats.completed} remaining. Includes completed scans with no faces.", style = MaterialTheme.typography.bodySmall)
                Text("Last scan update: ${java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.SHORT, java.text.DateFormat.SHORT).format(java.util.Date(stats.updatedAt))}", style = MaterialTheme.typography.bodySmall)
            }
            scopedActivity?.stage?.takeIf { it.isNotBlank() }?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
            HorizontalDivider()
            Text("Comparing saved faces", style = MaterialTheme.typography.titleSmall)
            if (scopedMatch != null && scopedMatch.indexGroups > 0 && scopedMatch.preparedGroups < scopedMatch.indexGroups) {
                val percent = PhotoBrowsePolicy.percent(scopedMatch.preparedGroups, scopedMatch.indexGroups) ?: 0
                Text("Refreshing saved group index: ${scopedMatch.preparedGroups} / ${scopedMatch.indexGroups} - $percent%")
                LinearProgressIndicator(progress = { percent / 100f }, modifier = Modifier.fillMaxWidth())
            } else if (scopedMatch != null && scopedMatch.windowGroups > 0 && scopedMatch.scoredGroups < scopedMatch.windowGroups) {
                val percent = PhotoBrowsePolicy.percent(scopedMatch.scoredGroups, scopedMatch.windowGroups) ?: 0
                Text("Current comparison window: ${scopedMatch.scoredGroups} / ${scopedMatch.windowGroups} groups - $percent%")
                LinearProgressIndicator(progress = { percent / 100f }, modifier = Modifier.fillMaxWidth())
            }
            if (scopedMatch?.waitingForAnalysis == true) Text("Waiting for the current comparison task.")
            else if (matchPercent != null) {
                Text("${if (scopedMatch?.background == true) "Background organization" else "People review"}: ${scopedMatch?.checkedGroups} / ${scopedMatch?.totalGroups} groups up to date · $matchPercent%")
                LinearProgressIndicator(progress = { matchPercent / 100f }, modifier = Modifier.fillMaxWidth())
            } else Text(if (checking) "Preparing the comparison index…" else "No comparison in progress.")
            Text("${scopedMatch?.mergedGroups ?: 0} automatic group merges recorded for this ${if (scopedMatch?.background == true) "background comparison" else "review comparison"}.")
            Text("Completed comparison windows are saved. Refreshing the index does not erase completed scans or merges.", style = MaterialTheme.typography.bodySmall)
            Text("Changed groups and affected matches are queued automatically. New photos or answers can add work; completed scans and merges stay saved. These percentages do not estimate time remaining.", style = MaterialTheme.typography.bodySmall)
            if (snapshot.paused) Text("Automatic grouping is paused.")
            if (snapshot.reviewResumeAt > System.currentTimeMillis()) TextButton(onClick = vm::resumePeopleReview) { Text("Resume questions now") }
            if (error != null) Text(error.orEmpty(), color = MaterialTheme.colorScheme.error)
        }
    }, confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } })
}
