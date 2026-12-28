package dev.androidstorage.explorer.ui

import android.os.Build
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Fingerprint
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import dev.androidstorage.explorer.ExplorerViewModel
import dev.androidstorage.explorer.FileActions
import dev.androidstorage.explorer.R
import dev.androidstorage.explorer.data.Checksums
import dev.androidstorage.explorer.data.Fact
import dev.androidstorage.explorer.data.FactGroup
import dev.androidstorage.explorer.data.FileDetails
import dev.androidstorage.explorer.data.FileInspector
import dev.androidstorage.explorer.data.FileItem
import dev.androidstorage.explorer.data.FileKind
import dev.androidstorage.explorer.data.FileRepo
import dev.androidstorage.explorer.data.Fmt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.io.File

/** Everything known about one file or folder, grouped; a tap on a value copies it. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DetailsScreen(vm: ExplorerViewModel, item: FileItem, snackbar: SnackbarHostState) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    // A folder is walked first (it can take a while); its size and contents then fill in.
    val folder by produceState<FileDetails?>(null, item.path) {
        if (item.isDir) value = FileRepo.details(item)
    }
    val groups by produceState<List<FactGroup>?>(null, item.path, folder) {
        value = FileInspector.inspect(ctx, item, folder)
    }
    var checksums by remember(item.path) { mutableStateOf<Checksums?>(null) }

    fun copy(label: String, value: String) {
        FileActions.copyText(ctx, label, value)
        // Android 13 and later show their own notice when something is copied.
        if (Build.VERSION.SDK_INT < 33) scope.launch {
            snackbar.currentSnackbarData?.dismiss()
            snackbar.showSnackbar(ctx.getString(R.string.copied, label))
        }
    }

    fun everything(): String = buildString {
        groups.orEmpty().forEach { group ->
            if (isNotEmpty()) append('\n')
            append(group.title.uppercase()).append('\n')
            group.facts.forEach { append(it.label).append(": ").append(it.value.replace("\n", ", ")).append('\n') }
        }
        checksums?.let {
            append('\n').append(ctx.getString(R.string.info_integrity).uppercase()).append('\n')
            append("MD5: ").append(it.md5).append('\n')
            append("SHA-1: ").append(it.sha1).append('\n')
            append("SHA-256: ").append(it.sha256).append('\n')
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = {
                    IconButton(onClick = { vm.back() }) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, stringResource(R.string.back))
                    }
                },
                title = { Text(stringResource(R.string.details)) },
                actions = {
                    if (groups != null) IconButton(onClick = { copy(item.name, everything()) }) {
                        Icon(Icons.Rounded.ContentCopy, stringResource(R.string.copy_all))
                    }
                    if (!item.isDir && item.canRead) IconButton(onClick = { FileActions.open(ctx, item, chooser = true) }) {
                        Icon(Icons.AutoMirrored.Rounded.OpenInNew, stringResource(R.string.open_with))
                    }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { pad ->
        LazyColumn(
            contentPadding = PaddingValues(top = pad.calculateTopPadding(), bottom = pad.calculateBottomPadding() + 32.dp),
        ) {
            item { DetailsHeader(item, folder) }
            val shown = groups
            if (shown == null) {
                item { LinearProgressIndicator(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 24.dp)) }
            } else {
                shown.forEachIndexed { g, group ->
                    item(key = "group$g") { GroupTitle(group.title) }
                    itemsIndexed(group.facts, key = { i, _ -> "group$g:$i" }) { _, fact ->
                        FactRow(fact) { copy(fact.label, fact.value) }
                    }
                }
                if (!item.isDir && item.canRead && item.size > 0) {
                    item(key = "checksums") {
                        ChecksumSection(item, checksums, onDone = { checksums = it }, onCopy = ::copy)
                    }
                }
            }
        }
    }
}

/** Picture (or icon), name, and what it is at a glance. */
@Composable
private fun DetailsHeader(item: FileItem, folder: FileDetails?) {
    val ctx = LocalContext.current
    val kind = item.kind
    Row(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        if ((kind == FileKind.IMAGE || kind == FileKind.VIDEO) && item.canRead) {
            val request = remember(item.path, item.size, item.modified) {
                ImageRequest.Builder(ctx)
                    .data(File(item.path))
                    .memoryCacheKeyExtra("v", "${item.size}:${item.modified}")
                    .build()
            }
            Box(Modifier.size(72.dp).clip(RoundedCornerShape(16.dp))) {
                IconBubble(kindIcon(kind), size = 72, tint = kindColor(kind))
                AsyncImage(request, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.size(72.dp))
            }
        } else {
            IconBubble(kindIcon(kind), size = 72, tint = kindColor(kind))
        }
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f)) {
            Text(item.name, style = MaterialTheme.typography.titleLarge, maxLines = 3, overflow = TextOverflow.Ellipsis)
            val size = when {
                !item.isDir -> Fmt.size(item.size)
                folder != null -> Fmt.size(folder.bytes)
                else -> null
            }
            val parts = listOfNotNull(
                rememberDuration(item)?.let(Fmt::duration),
                size,
                item.modified.takeIf { it > 0 }?.let(Fmt::date),
            )
            Text(
                parts.joinToString(" · "),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun GroupTitle(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 20.dp, bottom = 4.dp),
    )
}

@Composable
private fun FactRow(fact: Fact, onCopy: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Column(
        Modifier
            .fillMaxWidth()
            .clickable(onClickLabel = stringResource(R.string.copy), onClick = onCopy)
            .padding(horizontal = 16.dp, vertical = 8.dp),
    ) {
        Text(
            fact.label,
            style = MaterialTheme.typography.labelMedium,
            color = if (fact.warning) scheme.error else scheme.onSurfaceVariant,
        )
        Text(
            fact.value,
            style = MaterialTheme.typography.bodyLarge,
            fontFamily = if (fact.mono) FontFamily.Monospace else FontFamily.Default,
            color = if (fact.warning) scheme.error else scheme.onSurface,
        )
    }
}

/** MD5, SHA-1 and SHA-256, worked out only when asked: a big file takes a while to read. */
@Composable
private fun ChecksumSection(
    item: FileItem,
    checksums: Checksums?,
    onDone: (Checksums) -> Unit,
    onCopy: (String, String) -> Unit,
) {
    val scope = rememberCoroutineScope()
    var job by remember(item.path) { mutableStateOf<Job?>(null) }
    var progress by remember(item.path) { mutableFloatStateOf(0f) }
    var failed by remember(item.path) { mutableStateOf(false) }
    Column {
        GroupTitle(stringResource(R.string.info_integrity))
        when {
            checksums != null -> {
                listOf("MD5" to checksums.md5, "SHA-1" to checksums.sha1, "SHA-256" to checksums.sha256).forEach { (name, value) ->
                    FactRow(Fact(name, value, mono = true)) { onCopy(name, value) }
                }
            }
            job != null -> Row(
                Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                LinearProgressIndicator(progress = { progress }, modifier = Modifier.weight(1f))
                Text("${(progress * 100).toInt()} %", style = MaterialTheme.typography.labelLarge)
                TextButton(onClick = { job?.cancel(); job = null }) { Text(stringResource(R.string.cancel)) }
            }
            else -> Column(Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
                Text(
                    stringResource(if (failed) R.string.cannot_read else R.string.info_integrity_hint),
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (failed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                )
                FilledTonalButton(
                    onClick = {
                        failed = false
                        progress = 0f
                        job = scope.launch {
                            runCatching { FileInspector.checksums(item.path) { progress = it } }
                                .onSuccess(onDone)
                                .onFailure { if (it !is CancellationException) failed = true }
                            job = null
                        }
                    },
                    modifier = Modifier.padding(top = 8.dp),
                ) {
                    Icon(Icons.Rounded.Fingerprint, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.info_calculate))
                }
            }
        }
    }
}
