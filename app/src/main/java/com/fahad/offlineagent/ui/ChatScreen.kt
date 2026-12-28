package com.fahad.offlineagent.ui

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.StickyNote2
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Apps
import androidx.compose.material.icons.outlined.ArrowDownward
import androidx.compose.material.icons.outlined.ArrowDropDown
import androidx.compose.material.icons.outlined.ArrowUpward
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.BatteryStd
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Menu
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material.icons.outlined.PhotoLibrary
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.StopCircle
import androidx.compose.material.icons.outlined.Timer
import androidx.compose.material.icons.automirrored.outlined.VolumeUp
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SmallFloatingActionButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.fahad.offlineagent.data.ModelFormat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean

private val Online = Color(0xFF3E9B6B)

@Composable
fun ChatScreen(vm: ChatViewModel = viewModel(factory = ChatViewModel.Factory)) {
    val ui by vm.ui.collectAsStateWithLifecycle()
    val drawerState = rememberDrawerState(DrawerValue.Closed)
    val drawerScope = rememberCoroutineScope()

    // Drawer open state lives in Compose, not the ViewModel: a swipe or a tap
    // outside changes drawerState directly, and mirroring it in the ViewModel
    // used to desync (menu tap looked like "already open" and did nothing).
    ModalNavigationDrawer(
        drawerState = drawerState,
        drawerContent = {
            HistoryDrawer(
                threads = ui.threads,
                activeId = ui.activeThreadId,
                onOpen = { id ->
                    vm.openThread(id)
                    drawerScope.launch { drawerState.close() }
                },
                onDelete = vm::deleteThread,
                onNewChat = {
                    vm.newChat()
                    drawerScope.launch { drawerState.close() }
                },
                onNotes = {
                    vm.showNotes()
                    drawerScope.launch { drawerState.close() }
                },
                onSettings = {
                    vm.showSettings()
                    drawerScope.launch { drawerState.close() }
                },
                onClose = { drawerScope.launch { drawerState.close() } },
            )
        },
    ) {
        Scaffold(
            containerColor = MaterialTheme.colorScheme.background,
            contentWindowInsets = WindowInsets(0, 0, 0, 0),
            topBar = {
                AppTopBar(
                    ui = ui,
                    onMenu = {
                        drawerScope.launch {
                            if (drawerState.isOpen) drawerState.close() else drawerState.open()
                        }
                    },
                    vm = vm,
                )
            },
        ) { padding ->
            Box(Modifier.fillMaxSize().padding(padding)) {
                when (ui.phase) {
                    Phase.NeedsModel -> ModelSetup(ui, vm)
                    Phase.Error -> ErrorState(ui.error, vm::loadEngine, vm::chooseAnotherModel)
                    // Loading runs in the background on the current screen; chat
                    // input is disabled until the model reports ready.
                    Phase.Loading, Phase.Ready -> when (ui.screen) {
                        Screen.Chat -> ChatBody(ui, vm)
                        Screen.Notes -> NotesScreen(ui.notes, vm::deleteNote)
                        Screen.Settings -> ui.settings?.let { s ->
                            SettingsScreen(
                                settings = s,
                                capabilities = ui.capabilities,
                                voiceAvailable = ui.voiceAvailable,
                                modelBusy = ui.modelBusy,
                                modelProgress = ui.modelProgress,
                                modelLoaded = ui.phase == Phase.Ready,
                                notice = ui.notice,
                                error = ui.error,
                                onThemeChange = vm::setTheme,
                                onSpeakRepliesChange = vm::setSpeakReplies,
                                onSave = vm::saveSettings,
                                onRestorePrompt = vm::restorePrompt,
                                onClearHistory = vm::clearHistory,
                                onImportModel = vm::importModel,
                                onDownloadModel = vm::downloadModel,
                                onDownloadRecommended = vm::downloadRecommended,
                                onCancelModel = vm::cancelModelTask,
                                onDeleteModel = vm::deleteModel,
                                onLoadModel = vm::loadEngine,
                                onSelectModel = vm::selectModel,
                                onAttachMmproj = vm::importMmproj,
                                onRemoveMmproj = vm::removeMmproj,
                                onMemoryEnabledChange = vm::setMemoryEnabled,
                                onClearMemories = vm::clearMemories,
                            )
                        } ?: LoadingState()
                    }
                }
            }
        }
    }
}

// ---------------------------------------------------------------- top bar ---

@Composable
private fun AppTopBar(ui: ChatUiState, onMenu: () -> Unit, vm: ChatViewModel) {
    var modelMenu by remember { mutableStateOf(false) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let(vm::importModel)
    }
    val s = ui.settings
    val models = s?.models.orEmpty()
    val activeName = models.firstOrNull { it.active }?.name
    val canSwitchModels = ui.modelBusy == ModelBusy.Idle || ui.modelBusy == ModelBusy.Loading

    Column(
        Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.background)
            .statusBarsPadding()
    ) {
        Row(
            Modifier.fillMaxWidth().height(58.dp).padding(horizontal = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (ui.screen == Screen.Chat) {
                IconButton(onClick = onMenu) {
                    Icon(Icons.Outlined.Menu, contentDescription = "Chat history", modifier = Modifier.size(22.dp))
                }
                Column(Modifier.weight(1f).padding(start = 2.dp)) {
                    Text(
                        activeName ?: "Offline Agent",
                        style = MaterialTheme.typography.titleSmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    val loadingModel = ui.phase == Phase.Loading ||
                        ui.modelBusy == ModelBusy.Loading ||
                        ui.modelBusy == ModelBusy.Downloading ||
                        ui.modelBusy == ModelBusy.Importing
                    val subtitle = when {
                        ui.phase == Phase.NeedsModel && ui.modelBusy == ModelBusy.Idle -> "No model installed"
                        ui.modelBusy == ModelBusy.Downloading ->
                            "Downloading ${((ui.modelProgress ?: 0f) * 100).toInt()}%…"
                        ui.modelBusy == ModelBusy.Importing ->
                            "Importing ${((ui.modelProgress ?: 0f) * 100).toInt()}%…"
                        loadingModel -> "Loading model…"
                        ui.phase == Phase.Error -> "Model failed to load"
                        s == null -> "Loading model…"
                        else -> "Ready · ${s.format.label} · ${s.contextSize} ctx"
                    }
                    Box(Modifier.fillMaxWidth()) {
                        Row(
                            Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .clickable { modelMenu = true }
                                .padding(end = 2.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            if (loadingModel || ui.phase == Phase.Loading) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(11.dp),
                                    strokeWidth = 1.5.dp,
                                    color = MaterialTheme.colorScheme.primary,
                                )
                            } else {
                                Box(
                                    Modifier
                                        .size(5.dp)
                                        .clip(CircleShape)
                                        .background(if (ui.phase == Phase.Ready) Online else MaterialTheme.colorScheme.outline)
                                )
                            }
                            Spacer(Modifier.width(6.dp))
                            Text(
                                subtitle,
                                style = MaterialTheme.typography.labelSmall,
                                color = if (loadingModel) MaterialTheme.colorScheme.primary
                                else MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f, fill = false),
                            )
                            Icon(
                                Icons.Outlined.ArrowDropDown,
                                contentDescription = "Change model",
                                modifier = Modifier.size(18.dp),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        DropdownMenu(
                            expanded = modelMenu,
                            onDismissRequest = { modelMenu = false },
                        ) {
                            if (models.isEmpty()) {
                                DropdownMenuItem(
                                    text = {
                                        Text(
                                            "No added models yet",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    },
                                    onClick = {},
                                    enabled = false,
                                )
                            } else {
                                Text(
                                    "Added models",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                                )
                                models.forEach { m ->
                                    DropdownMenuItem(
                                        text = {
                                            Column {
                                                Text(
                                                    m.name,
                                                    style = MaterialTheme.typography.bodyMedium,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis,
                                                )
                                                Text(
                                                    "${m.format.label} · ${m.sizeText}",
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                    maxLines = 1,
                                                )
                                            }
                                        },
                                        leadingIcon = if (m.active) {
                                            {
                                                Icon(
                                                    Icons.Outlined.Check,
                                                    contentDescription = "Active model",
                                                    modifier = Modifier.size(18.dp),
                                                    tint = MaterialTheme.colorScheme.primary,
                                                )
                                            }
                                        } else {
                                            null
                                        },
                                        onClick = {
                                            modelMenu = false
                                            vm.selectModel(m.id)
                                        },
                                        enabled = canSwitchModels,
                                    )
                                }
                                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                            }
                            DropdownMenuItem(
                                text = { Text("Add model file…") },
                                onClick = {
                                    modelMenu = false
                                    picker.launch(arrayOf("*/*"))
                                },
                                enabled = canSwitchModels,
                            )
                            if (ui.phase == Phase.Ready || ui.phase == Phase.Loading) {
                                DropdownMenuItem(
                                    text = { Text("Manage models") },
                                    onClick = {
                                        modelMenu = false
                                        vm.showSettings()
                                    },
                                )
                            }
                        }
                    }
                }
                if (ui.phase == Phase.Ready && ui.contextWindow > 0) {
                    val pct = ((ui.contextUsed.toFloat() / ui.contextWindow) * 100).toInt().coerceIn(0, 100)
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                        modifier = Modifier.padding(end = 4.dp),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                "✦ $pct%",
                                style = MaterialTheme.typography.labelSmall,
                                color = if (pct >= 85) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                            )
                        }
                    }
                }
                IconButton(onClick = vm::newChat, enabled = ui.phase == Phase.Ready) {
                    Icon(Icons.Outlined.Add, contentDescription = "New chat", modifier = Modifier.size(22.dp))
                }
            } else {
                IconButton(onClick = vm::backToChat) {
                    Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "Back", modifier = Modifier.size(22.dp))
                }
                Text(
                    text = if (ui.screen == Screen.Notes) "Saved notes" else "Settings",
                    style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.weight(1f),
                )
            }
        }
        HorizontalDivider(
            thickness = 0.7.dp,
            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.8f),
        )
    }
}

// ----------------------------------------------------------------- drawer ---

@Composable
private fun HistoryDrawer(
    threads: List<ThreadUi>,
    activeId: Long?,
    onOpen: (Long) -> Unit,
    onDelete: (Long) -> Unit,
    onNewChat: () -> Unit,
    onNotes: () -> Unit,
    onSettings: () -> Unit,
    onClose: () -> Unit,
) {
    var query by rememberSaveable { mutableStateOf("") }
    val filtered = remember(threads, query) {
        if (query.isBlank()) threads
        else threads.filter { it.title.contains(query.trim(), ignoreCase = true) }
    }
    val grouped = remember(filtered) { filtered.groupBy { dayBucket(it.updatedAt) } }

    ModalDrawerSheet(
        modifier = Modifier.width(312.dp),
        drawerContainerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        // Handle insets inside the content column instead: the default sheet
        // insets plus our own padding pushed the footer under the nav bar.
        windowInsets = WindowInsets(0, 0, 0, 0),
    ) {
        Column(Modifier.fillMaxSize().statusBarsPadding()) {
            Row(
                Modifier.fillMaxWidth().padding(start = 18.dp, end = 6.dp, top = 10.dp, bottom = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("Chats", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                IconButton(onClick = onClose) {
                    Icon(Icons.Outlined.Close, contentDescription = "Close", modifier = Modifier.size(20.dp))
                }
            }

            Button(
                onClick = { onNewChat(); onClose() },
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                shape = RoundedCornerShape(12.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.primary,
                    contentColor = MaterialTheme.colorScheme.onPrimary,
                ),
            ) {
                Icon(Icons.Outlined.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text("New chat")
            }

            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                placeholder = { Text("Search chats", style = MaterialTheme.typography.bodyMedium) },
                leadingIcon = {
                    Icon(
                        Icons.Outlined.Search,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                },
                singleLine = true,
                shape = RoundedCornerShape(12.dp),
                textStyle = MaterialTheme.typography.bodyMedium,
                colors = OutlinedTextFieldDefaults.colors(
                    unfocusedBorderColor = MaterialTheme.colorScheme.outlineVariant,
                    focusedBorderColor = MaterialTheme.colorScheme.outline,
                    unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainer,
                    focusedContainerColor = MaterialTheme.colorScheme.surfaceContainer,
                ),
            )

            LazyColumn(
                Modifier.weight(1f),
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp),
            ) {
                val order = listOf("Today", "Yesterday", "Previous 7 days", "Previous 30 days", "Older")
                order.forEach { bucket ->
                    val bucketThreads = grouped[bucket] ?: return@forEach
                    item(key = "section-$bucket") {
                        Text(
                            bucket,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(start = 10.dp, top = 10.dp, bottom = 4.dp),
                        )
                    }
                    items(bucketThreads, key = { it.id }) { thread ->
                        ThreadRow(
                            thread = thread,
                            selected = thread.id == activeId,
                            onOpen = { onOpen(thread.id) },
                            onDelete = { onDelete(thread.id) },
                        )
                    }
                }
                if (filtered.isEmpty()) {
                    item {
                        Text(
                            if (threads.isEmpty()) "No chats yet. Start one below." else "No chats match “$query”.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(16.dp),
                        )
                    }
                }
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            Column(
                Modifier
                    .padding(horizontal = 8.dp)
                    .navigationBarsPadding()
                    .padding(top = 8.dp, bottom = 12.dp)
            ) {
                DrawerAction(Icons.AutoMirrored.Outlined.StickyNote2, "Saved notes") { onNotes(); onClose() }
                DrawerAction(Icons.Outlined.Settings, "Settings") { onSettings(); onClose() }
            }
        }
    }
}

@Composable
private fun ThreadRow(thread: ThreadUi, selected: Boolean, onOpen: () -> Unit, onDelete: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(if (selected) MaterialTheme.colorScheme.surfaceContainerHigh else Color.Transparent)
            .clickable(onClick = onOpen)
            .padding(start = 10.dp, end = 2.dp, top = 7.dp, bottom = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                thread.title.ifBlank { "Untitled" },
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                formatRelative(thread.updatedAt),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        IconButton(onClick = onDelete, modifier = Modifier.size(30.dp)) {
            Icon(
                Icons.Outlined.Delete,
                contentDescription = "Delete chat",
                modifier = Modifier.size(15.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.75f),
            )
        }
    }
}

@Composable
private fun DrawerAction(icon: ImageVector, label: String, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, contentDescription = null, modifier = Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.width(12.dp))
        Text(label, style = MaterialTheme.typography.bodyMedium)
    }
}

// -------------------------------------------------------------- chat body ---

@Composable
private fun ChatBody(ui: ChatUiState, vm: ChatViewModel) {
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    var draft by rememberSaveable { mutableStateOf("") }
    var editingMessage by remember { mutableStateOf<ChatMessage?>(null) }
    val focus = remember { FocusRequester() }
    val interactive = ui.phase == Phase.Ready

    // Dictated voice text lands in the draft once and is consumed.
    LaunchedEffect(ui.dictationText) {
        ui.dictationText?.let { spoken ->
            draft = if (draft.isBlank()) spoken else draft.trimEnd() + " " + spoken
            vm.consumeDictation()
            focus.requestFocus()
        }
    }

    // Auto-follow ("stick to the bottom") while messages arrive or the reply
    // streams, but yield as soon as the user scrolls up to read older text.
    val userGesture = remember { AtomicBoolean(false) }
    var autoFollow by remember { mutableStateOf(true) }
    // Start from a sentinel so the first render of a restored conversation is
    // treated as a thread change and jumps straight to the latest message
    // instead of animating up from the first one.
    var lastFollowThread by remember { mutableStateOf<Long?>(null) }
    var lastFollowCount by remember { mutableStateOf(0) }

    val messageCount = ui.messages.size
    val lastTextLength = ui.messages.lastOrNull()?.text?.length ?: 0

    LaunchedEffect(ui.activeThreadId, messageCount, lastTextLength) {
        val threadChanged = lastFollowThread != ui.activeThreadId
        val newMessages = messageCount > lastFollowCount
        lastFollowThread = ui.activeThreadId
        lastFollowCount = messageCount
        if (messageCount == 0) {
            autoFollow = true
            return@LaunchedEffect
        }
        if (threadChanged || newMessages) autoFollow = true
        if (!autoFollow) return@LaunchedEffect
        // Give the list a frame to lay out the new/changed item, then follow.
        withFrameNanos { }
        if (!autoFollow || userGesture.get()) return@LaunchedEffect
        scrollChatToBottom(
            listState = listState,
            itemCount = messageCount,
            animated = !threadChanged,
        )
    }

    // Remember when scrolling was started by the user (drag / fling), so
    // programmatic auto-scroll never flips the follow flag.
    LaunchedEffect(listState) {
        listState.interactionSource.interactions.collect { interaction ->
            if (interaction is DragInteraction.Start) userGesture.set(true)
        }
    }

    // User-driven scrolling updates whether we keep following; it settles when
    // the drag/fling ends.
    LaunchedEffect(listState) {
        var gestureScrolling = false
        snapshotFlow<Triple<Int, Int, Boolean>> {
            Triple(
                listState.firstVisibleItemIndex,
                listState.firstVisibleItemScrollOffset,
                listState.isScrollInProgress,
            )
        }
            .distinctUntilChanged()
            .collect { sample ->
                val scrolling = sample.third
                if (userGesture.get() && scrolling) gestureScrolling = true
                if (gestureScrolling && userGesture.get()) {
                    autoFollow = listState.isNearBottom()
                    if (!scrolling) {
                        gestureScrolling = false
                        userGesture.set(false)
                    }
                }
            }
    }

    val nearBottom by remember { derivedStateOf { listState.isNearBottom() } }

    Column(Modifier.fillMaxSize()) {
        Box(Modifier.weight(1f)) {
            if (ui.messages.isEmpty()) {
                EmptyState(
                    modifier = Modifier.fillMaxSize(),
                    onPick = {
                        if (interactive) {
                            draft = it
                            focus.requestFocus()
                        }
                    },
                )
            } else {
                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(20.dp),
                ) {
                    items(ui.messages, key = { it.id }, contentType = { it.role }) { msg ->
                        MessageRow(
                            msg = msg,
                            speaking = ui.speakingMessageId == msg.id,
                            onEdit = { editingMessage = msg },
                            onSpeak = { vm.toggleSpeak(msg.id) },
                            onRegenerate = { vm.regenerateMessage(msg.id) },
                        )
                    }
                }
            }

            if (ui.messages.size > 2 && !nearBottom) {
                SmallFloatingActionButton(
                    onClick = {
                        userGesture.set(false)
                        autoFollow = true
                        scope.launch {
                            scrollChatToBottom(
                                listState = listState,
                                itemCount = ui.messages.size,
                                animated = true,
                            )
                        }
                    },
                    modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 10.dp),
                    containerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                    contentColor = MaterialTheme.colorScheme.onSurface,
                    shape = CircleShape,
                ) {
                    Icon(Icons.Outlined.ArrowDownward, contentDescription = "Jump to latest", modifier = Modifier.size(18.dp))
                }
            }
        }

        if (interactive && ui.contextWindow > 0) {
            ContextMeter(
                used = ui.contextUsed,
                window = ui.contextWindow,
                remaining = ui.contextRemaining,
            )
        }
        Composer(
            value = draft,
            onValueChange = { draft = it },
            enabled = interactive,
            generating = ui.generating,
            focus = focus,
            vision = ui.capabilities.vision,
            pendingImage = ui.pendingImage,
            voiceAvailable = ui.voiceAvailable,
            listening = ui.listening,
            onAttachImage = vm::attachImage,
            onClearImage = vm::clearPendingImage,
            onVoice = vm::startDictation,
            onVoiceDenied = { vm.postNotice("Microphone permission is needed for voice input") },
            onSend = {
                draft = ""
                userGesture.set(false)
                autoFollow = true
                vm.send(it)
            },
            onStop = vm::stop,
        )
    }

    editingMessage?.let { msg ->
        EditMessageDialog(
            message = msg,
            onDismiss = { editingMessage = null },
            onConfirm = { newText ->
                editingMessage = null
                vm.editMessage(msg.id, newText)
            },
        )
    }
}

@Composable
private fun ContextMeter(used: Int, window: Int, remaining: Int) {
    val fraction = if (window > 0) (used.toFloat() / window).coerceIn(0f, 1f) else 0f
    val barColor = if (fraction >= 0.85f) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary
    Surface(color = MaterialTheme.colorScheme.surfaceContainerLow) {
        Column(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 6.dp)
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "Context",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.weight(1f))
                Text(
                    "$used / $window tokens · $remaining left",
                    style = MaterialTheme.typography.labelSmall,
                    color = if (fraction >= 0.85f) MaterialTheme.colorScheme.error
                    else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Spacer(Modifier.height(3.dp))
            LinearProgressIndicator(
                progress = { fraction },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(3.dp)
                    .clip(RoundedCornerShape(2.dp)),
                color = barColor,
                trackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
            )
        }
    }
}

@Composable
private fun EditMessageDialog(
    message: ChatMessage,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit,
) {
    var text by remember(message.id) { mutableStateOf(message.text) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Edit message") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it },
                    modifier = Modifier.fillMaxWidth(),
                    minLines = 2,
                    maxLines = 6,
                    shape = RoundedCornerShape(12.dp),
                )
                Text(
                    "The reply will be regenerated from this edited message.",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onConfirm(text) },
                enabled = text.trim().isNotEmpty() && text.trim() != message.text,
            ) { Text("Save & regenerate") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
    )
}

private fun LazyListState.isNearBottom(thresholdPx: Float = 120f): Boolean {
    val info = layoutInfo
    if (info.totalItemsCount == 0) return true
    val last = info.visibleItemsInfo.lastOrNull() ?: return false
    val viewportEnd = info.viewportEndOffset - info.afterContentPadding
    return last.index >= info.totalItemsCount - 1 &&
        last.offset + last.size <= viewportEnd + thresholdPx
}

/**
 * Scrolls the chat to the true end of the list (bottom of the last item, even
 * when that item is taller than the viewport).
 */
private suspend fun scrollChatToBottom(
    listState: LazyListState,
    itemCount: Int,
    animated: Boolean,
) {
    if (itemCount <= 0) return
    val lastIndex = itemCount - 1
    var info = listState.layoutInfo
    var lastVisible = info.visibleItemsInfo.lastOrNull()
    if (lastVisible == null || lastVisible.index < lastIndex) {
        if (animated) listState.animateScrollToItem(lastIndex) else listState.scrollToItem(lastIndex)
        withFrameNanos { }
        info = listState.layoutInfo
        lastVisible = info.visibleItemsInfo.lastOrNull()
    }
    val endItem = lastVisible?.takeIf { it.index == lastIndex } ?: return
    val viewportEnd = info.viewportEndOffset - info.afterContentPadding
    val gap = endItem.offset + endItem.size - viewportEnd
    if (gap > 0) {
        if (animated) {
            listState.animateScrollBy(gap.toFloat(), tween(durationMillis = 150))
        } else {
            listState.scrollBy(gap.toFloat())
        }
    }
}

// -------------------------------------------------------------- empty state --

private data class Suggestion(
    val icon: ImageVector,
    val title: String,
    val subtitle: String,
    val prompt: String,
)

@Composable
private fun EmptyState(modifier: Modifier, onPick: (String) -> Unit) {
    val suggestions = remember {
        listOf(
            Suggestion(Icons.Outlined.Search, "Search web", "Latest news & facts", "Search the web for latest tech news"),
            Suggestion(Icons.Outlined.Edit, "Search notes", "Offline local RAG", "Search my notes for call Ali"),
            Suggestion(Icons.Outlined.AutoAwesome, "Brainstorm", "Explain & synthesize", "Explain quantum computing in simple terms"),
            Suggestion(Icons.Outlined.Timer, "Set a timer", "10 minutes for tea", "Set a 10 minute timer for tea"),
        )
    }

    Column(
        modifier = modifier.verticalScroll(rememberScrollState()).padding(horizontal = 20.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Spacer(Modifier.height(40.dp))
        Surface(shape = CircleShape, color = MaterialTheme.colorScheme.primary, modifier = Modifier.size(56.dp)) {
            Box(contentAlignment = Alignment.Center) {
                Text("✦", color = MaterialTheme.colorScheme.onPrimary, fontSize = 22.sp)
            }
        }
        Spacer(Modifier.height(18.dp))
        Text(
            "How can I help you today?",
            style = MaterialTheme.typography.headlineSmall,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(8.dp))
        Text(
            "An assistant that runs entirely on this phone. Ask a question, or let it act — timers, notes, apps and device info.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(26.dp))

        suggestions.chunked(2).forEach { pair ->
            Row(
                Modifier.fillMaxWidth().height(IntrinsicSize.Min),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                pair.forEach { s ->
                    SuggestionCard(s, Modifier.weight(1f).fillMaxHeight()) { onPick(s.prompt) }
                }
            }
            Spacer(Modifier.height(10.dp))
        }

        Spacer(Modifier.height(10.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(
                Icons.Outlined.Lock,
                contentDescription = null,
                modifier = Modifier.size(11.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.width(5.dp))
            Text(
                "On-device model · no data leaves your phone",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Spacer(Modifier.height(24.dp))
    }
}

@Composable
private fun SuggestionCard(s: Suggestion, modifier: Modifier, onClick: () -> Unit) {
    Surface(
        modifier = modifier.clip(RoundedCornerShape(16.dp)).clickable(onClick = onClick),
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Column(Modifier.padding(14.dp)) {
            Icon(
                s.icon,
                contentDescription = null,
                modifier = Modifier.size(19.dp),
                tint = MaterialTheme.colorScheme.onSurface,
            )
            Spacer(Modifier.height(10.dp))
            Text(s.title, style = MaterialTheme.typography.titleSmall)
            Spacer(Modifier.height(2.dp))
            Text(
                s.subtitle,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

// ---------------------------------------------------------------- messages ---

@Composable
private fun MessageRow(
    msg: ChatMessage,
    speaking: Boolean,
    onEdit: () -> Unit,
    onSpeak: () -> Unit,
    onRegenerate: () -> Unit,
) {
    if (msg.role == Role.User) {
        Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.End) {
            Surface(
                shape = RoundedCornerShape(20.dp, 20.dp, 6.dp, 20.dp),
                color = MaterialTheme.colorScheme.surfaceContainerHighest,
                modifier = Modifier.widthIn(max = 330.dp),
            ) {
                Column(Modifier.padding(horizontal = 10.dp, vertical = 8.dp)) {
                    if (msg.imagePath != null) {
                        LocalImage(
                            path = msg.imagePath,
                            modifier = Modifier
                                .width(190.dp)
                                .height(142.dp)
                                .clip(RoundedCornerShape(14.dp)),
                        )
                        if (msg.text.isNotBlank()) Spacer(Modifier.height(8.dp))
                    }
                    if (msg.text.isNotBlank()) {
                        Text(
                            msg.text,
                            style = MaterialTheme.typography.bodyLarge,
                            modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp),
                        )
                    }
                }
            }
            MessageActions(
                msg = msg,
                speaking = false,
                onSpeak = onSpeak,
                onEdit = onEdit,
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
            )
        }
    } else {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
            AssistantMark()
            Spacer(Modifier.width(11.dp))
            Column(Modifier.weight(1f)) {
                val hasThinking = msg.thinking.isNotBlank() || msg.thinkingStreaming
                val hasTools = msg.tools.isNotEmpty()
                val hasBody = hasThinking || hasTools || msg.text.isNotBlank()
                if (!hasBody) {
                    if (msg.streaming) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            TypingDots()
                            Spacer(Modifier.width(4.dp))
                            Text(
                                msg.activity ?: "Thinking…",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                    }
                } else {
                    if (hasThinking) {
                        ThinkingSection(
                            messageId = msg.id,
                            thinking = msg.thinking,
                            active = msg.thinkingStreaming && msg.streaming,
                            hasFollowingContent = msg.text.isNotBlank() || hasTools,
                        )
                        if (msg.text.isNotBlank() || hasTools || msg.streaming) Spacer(Modifier.height(8.dp))
                    }
                    if (hasTools) {
                        ToolActivities(msg.tools)
                        if (msg.text.isNotBlank() || msg.streaming) Spacer(Modifier.height(8.dp))
                    }
                    if (msg.text.isNotBlank()) MarkdownText(msg.text)
                    val runningTool = msg.tools.any { it.state == ToolActivityState.Running }
                    val showBottomIndicator = msg.streaming &&
                        (msg.text.isNotBlank() || (!msg.thinkingStreaming && !runningTool))
                    if (showBottomIndicator) {
                        Spacer(Modifier.height(4.dp))
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            TypingDots()
                            Spacer(Modifier.width(4.dp))
                            Text(
                                msg.activity ?: "Generating…",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                    }
                }
                if (!msg.streaming && msg.text.isNotBlank()) {
                    if (msg.inputTokens > 0 || msg.outputTokens > 0 || msg.durationMs > 0L) {
                        AssistantStats(msg)
                    }
                    MessageActions(
                        msg = msg,
                        speaking = speaking,
                        onSpeak = onSpeak,
                        onRegenerate = onRegenerate,
                    )
                }
            }
        }
    }
}

@Composable
private fun AssistantStats(msg: ChatMessage) {
    val secs = msg.durationMs / 1000f
    val tps = if (msg.tokensPerSec > 0f) msg.tokensPerSec
    else if (msg.durationMs > 0L) msg.outputTokens * 1000f / msg.durationMs else 0f
    val summary = buildString {
        append("Input ${msg.inputTokens} tok · Generated ${msg.outputTokens} tok")
        if (msg.inputTokens > 0 || msg.outputTokens > 0) {
            append(" · Total ${msg.inputTokens + msg.outputTokens} tok")
        }
        if (msg.durationMs > 0L) append(" · ${"%.2f".format(secs)}s")
        if (tps > 0f) append(" · ${"%.1f".format(tps)} tok/s")
    }
    Text(
        summary,
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.85f),
        modifier = Modifier.padding(top = 4.dp),
    )
}

@Composable
private fun ThinkingSection(
    messageId: Long,
    thinking: String,
    active: Boolean,
    hasFollowingContent: Boolean,
    modifier: Modifier = Modifier,
) {
    // -1 = automatic (open while thinking, auto-collapse once the answer starts),
    // 0/1 = user explicitly collapsed/expanded this message.
    var manual by rememberSaveable(messageId) { mutableStateOf(-1) }
    val autoExpanded = active || !hasFollowingContent
    val expanded = when (manual) {
        0 -> false
        1 -> true
        else -> autoExpanded
    }
    val chevronAngle by animateFloatAsState(
        targetValue = if (expanded) 180f else 0f,
        label = "thinkingChevron",
    )
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.65f)),
    ) {
        Column(Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { manual = if (expanded) 0 else 1 }
                    .padding(horizontal = 11.dp, vertical = 9.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    Icons.Outlined.AutoAwesome,
                    contentDescription = null,
                    tint = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(15.dp),
                )
                Spacer(Modifier.width(7.dp))
                Text(
                    if (active) "Thinking…" else "Thought process",
                    style = MaterialTheme.typography.labelMedium,
                    color = if (active) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
                if (active) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(12.dp),
                        strokeWidth = 1.5.dp,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    Spacer(Modifier.width(8.dp))
                }
                Icon(
                    Icons.Outlined.ExpandMore,
                    contentDescription = if (expanded) "Collapse thinking" else "Expand thinking",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(18.dp).rotate(chevronAngle),
                )
            }
            if (expanded && thinking.isNotBlank()) {
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                Text(
                    thinking.trim(),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                )
            }
        }
    }
}

@Composable
private fun ToolActivities(tools: List<ToolActivityUi>, modifier: Modifier = Modifier) {
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(5.dp)) {
        tools.forEach { tool ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                when (tool.state) {
                    ToolActivityState.Running -> CircularProgressIndicator(
                        modifier = Modifier.size(12.dp),
                        strokeWidth = 1.5.dp,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    ToolActivityState.Done -> Icon(
                        Icons.Outlined.CheckCircle,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(14.dp),
                    )
                    ToolActivityState.Failed -> Icon(
                        Icons.Outlined.ErrorOutline,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.error,
                        modifier = Modifier.size(14.dp),
                    )
                }
                Spacer(Modifier.width(7.dp))
                val label = when (tool.state) {
                    ToolActivityState.Running -> tool.progressLabel
                    ToolActivityState.Done -> tool.doneLabel
                    ToolActivityState.Failed -> tool.failedLabel
                }
                Text(
                    label,
                    style = MaterialTheme.typography.labelMedium,
                    color = if (tool.state == ToolActivityState.Running) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                )
            }
        }
    }
}

/** Draws an image file stored in app-private storage (downsampled off the main thread). */
@Composable
private fun LocalImage(path: String, modifier: Modifier = Modifier) {
    val bitmap by produceState<android.graphics.Bitmap?>(initialValue = null, path) {
        value = withContext(Dispatchers.IO) { decodeScaledBitmap(path, 720) }
    }
    val bmp = bitmap
    if (bmp != null) {
        Image(
            bitmap = bmp.asImageBitmap(),
            contentDescription = "Attached image",
            contentScale = ContentScale.Crop,
            modifier = modifier,
        )
    } else {
        Box(modifier.background(MaterialTheme.colorScheme.surfaceContainerHighest))
    }
}

private fun decodeScaledBitmap(path: String, maxDim: Int): android.graphics.Bitmap? = runCatching {
    val file = java.io.File(path)
    if (!file.exists() || file.length() <= 0L) return@runCatching null
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(path, bounds)
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return@runCatching null
    var sample = 1
    while (bounds.outWidth / sample > maxDim * 2 || bounds.outHeight / sample > maxDim * 2) sample *= 2
    val opts = BitmapFactory.Options().apply { inSampleSize = sample }
    BitmapFactory.decodeFile(path, opts)
}.getOrNull()

@Composable
private fun AssistantMark() {
    Surface(
        shape = CircleShape,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.size(24.dp),
    ) {
        Box(contentAlignment = Alignment.Center) {
            Text("✦", color = MaterialTheme.colorScheme.onPrimary, fontSize = 11.sp)
        }
    }
}

@Composable
private fun MessageActions(
    msg: ChatMessage,
    speaking: Boolean,
    onSpeak: () -> Unit,
    modifier: Modifier = Modifier.padding(top = 2.dp),
    onEdit: (() -> Unit)? = null,
    onRegenerate: (() -> Unit)? = null,
    horizontalArrangement: Arrangement.Horizontal = Arrangement.Start,
) {
    val clipboard = LocalClipboardManager.current
    var copied by remember(msg.text) { mutableStateOf(false) }

    Row(
        modifier,
        horizontalArrangement = horizontalArrangement,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(
            onClick = { clipboard.setText(AnnotatedString(msg.text)); copied = true },
            modifier = Modifier.size(28.dp),
        ) {
            Icon(
                if (copied) Icons.Outlined.Check else Icons.Outlined.ContentCopy,
                contentDescription = if (copied) "Copied" else "Copy message",
                modifier = Modifier.size(14.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.85f),
            )
        }
        if (msg.role == Role.Agent && !msg.streaming) {
            IconButton(
                onClick = onSpeak,
                modifier = Modifier.size(28.dp),
            ) {
                Icon(
                    if (speaking) Icons.Outlined.StopCircle else Icons.AutoMirrored.Outlined.VolumeUp,
                    contentDescription = if (speaking) "Stop reading aloud" else "Read reply aloud",
                    modifier = Modifier.size(15.dp),
                    tint = if (speaking) MaterialTheme.colorScheme.primary
                    else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.85f),
                )
            }
            if (onRegenerate != null) {
                IconButton(
                    onClick = onRegenerate,
                    modifier = Modifier.size(28.dp),
                ) {
                    Icon(
                        Icons.Outlined.Refresh,
                        contentDescription = "Regenerate response",
                        modifier = Modifier.size(15.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.85f),
                    )
                }
            }
        }
        if (msg.role == Role.User && !msg.streaming && onEdit != null && msg.dbId != null) {
            IconButton(
                onClick = onEdit,
                modifier = Modifier.size(28.dp),
            ) {
                Icon(
                    Icons.Outlined.Edit,
                    contentDescription = "Edit message",
                    modifier = Modifier.size(14.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.85f),
                )
            }
        }
        if (copied) {
            Text(
                "Copied",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.width(4.dp))
        }
        Text(
            formatTime(msg.timestamp),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.75f),
        )
    }
}

@Composable
private fun TypingDots() {
    val transition = rememberInfiniteTransition(label = "typing")
    Row(Modifier.height(24.dp), verticalAlignment = Alignment.CenterVertically) {
        repeat(3) { i ->
            val alpha by transition.animateFloat(
                initialValue = 0.25f,
                targetValue = 1f,
                animationSpec = infiniteRepeatable(
                    animation = tween(durationMillis = 600, delayMillis = i * 170),
                    repeatMode = RepeatMode.Reverse,
                ),
                label = "dot$i",
            )
            Box(
                Modifier
                    .padding(end = 5.dp)
                    .size(6.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = alpha))
            )
        }
    }
}

// ---------------------------------------------------------------- composer ---

@Composable
private fun Composer(
    value: String,
    onValueChange: (String) -> Unit,
    enabled: Boolean,
    generating: Boolean,
    focus: FocusRequester,
    vision: Boolean,
    pendingImage: String?,
    voiceAvailable: Boolean,
    listening: Boolean,
    onAttachImage: (Uri) -> Unit,
    onClearImage: () -> Unit,
    onVoice: () -> Unit,
    onVoiceDenied: () -> Unit,
    onSend: (String) -> Unit,
    onStop: () -> Unit,
) {
    val context = LocalContext.current
    val imagePicker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        uri?.let(onAttachImage)
    }
    val audioPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) onVoice() else onVoiceDenied()
    }

    Column(
        Modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .imePadding()
            .padding(horizontal = 12.dp)
            .padding(top = 4.dp, bottom = 8.dp)
    ) {
        if (pendingImage != null) {
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            ) {
                Row(
                    Modifier.padding(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    LocalImage(
                        path = pendingImage,
                        modifier = Modifier.size(52.dp).clip(RoundedCornerShape(12.dp)),
                    )
                    Spacer(Modifier.width(10.dp))
                    Text(
                        "Image attached",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f),
                    )
                    IconButton(onClick = onClearImage, modifier = Modifier.size(32.dp)) {
                        Icon(
                            Icons.Outlined.Close,
                            contentDescription = "Remove attached image",
                            modifier = Modifier.size(17.dp),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
            Spacer(Modifier.height(6.dp))
        }
        Surface(
            shape = RoundedCornerShape(26.dp),
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        ) {
            Row(
                Modifier.fillMaxWidth().padding(start = if (vision || voiceAvailable) 6.dp else 16.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
                verticalAlignment = Alignment.Bottom,
            ) {
                if (vision) {
                    IconButton(
                        onClick = {
                            imagePicker.launch(
                                PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                            )
                        },
                        enabled = enabled && !generating,
                        modifier = Modifier.size(36.dp),
                    ) {
                        Icon(
                            Icons.Outlined.PhotoLibrary,
                            contentDescription = "Attach image",
                            modifier = Modifier.size(19.dp),
                            tint = if (enabled && !generating) MaterialTheme.colorScheme.onSurfaceVariant
                            else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f),
                        )
                    }
                }
                if (voiceAvailable) {
                    IconButton(
                        onClick = {
                            if (listening) {
                                onVoice()
                            } else {
                                val granted = ContextCompat.checkSelfPermission(
                                    context,
                                    Manifest.permission.RECORD_AUDIO,
                                ) == PackageManager.PERMISSION_GRANTED
                                if (granted) onVoice() else audioPermission.launch(Manifest.permission.RECORD_AUDIO)
                            }
                        },
                        enabled = enabled && !generating,
                        modifier = Modifier.size(36.dp),
                    ) {
                        Icon(
                            if (listening) Icons.Outlined.StopCircle else Icons.Outlined.Mic,
                            contentDescription = if (listening) "Stop voice input" else "Voice input",
                            modifier = Modifier.size(19.dp),
                            tint = when {
                                listening -> MaterialTheme.colorScheme.error
                                enabled && !generating -> MaterialTheme.colorScheme.onSurfaceVariant
                                else -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f)
                            },
                        )
                    }
                }
                BasicTextField(
                    value = value,
                    onValueChange = onValueChange,
                    enabled = enabled,
                    modifier = Modifier.weight(1f).padding(vertical = 8.dp).focusRequester(focus),
                    textStyle = MaterialTheme.typography.bodyLarge.copy(color = MaterialTheme.colorScheme.onSurface),
                    cursorBrush = SolidColor(MaterialTheme.colorScheme.onSurface),
                    maxLines = 6,
                    decorationBox = { inner ->
                        Box {
                            if (value.isEmpty()) {
                                Text(
                                    when {
                                        !enabled -> "Loading model…"
                                        pendingImage != null -> "Ask about this image…"
                                        else -> "Message Offline Agent…"
                                    },
                                    style = MaterialTheme.typography.bodyLarge,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.75f),
                                )
                            }
                            inner()
                        }
                    },
                )
                Spacer(Modifier.width(6.dp))
                if (generating) {
                    FilledIconButton(
                        onClick = onStop,
                        modifier = Modifier.size(36.dp),
                        shape = CircleShape,
                        colors = IconButtonDefaults.filledIconButtonColors(
                            containerColor = MaterialTheme.colorScheme.primary,
                            contentColor = MaterialTheme.colorScheme.onPrimary,
                        ),
                    ) {
                        Icon(Icons.Outlined.StopCircle, contentDescription = "Stop", modifier = Modifier.size(19.dp))
                    }
                } else {
                    FilledIconButton(
                        onClick = { onSend(value) },
                        enabled = enabled && (value.isNotBlank() || pendingImage != null),
                        modifier = Modifier.size(36.dp),
                        shape = CircleShape,
                        colors = IconButtonDefaults.filledIconButtonColors(
                            containerColor = MaterialTheme.colorScheme.primary,
                            contentColor = MaterialTheme.colorScheme.onPrimary,
                            disabledContainerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                            disabledContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                        ),
                    ) {
                        Icon(Icons.Outlined.ArrowUpward, contentDescription = "Send", modifier = Modifier.size(19.dp))
                    }
                }
            }
        }
        Spacer(Modifier.height(6.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
            Icon(
                Icons.Outlined.Lock,
                contentDescription = null,
                modifier = Modifier.size(10.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.8f),
            )
            Spacer(Modifier.width(4.dp))
            Text(
                "On-device model · replies can be wrong",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.8f),
            )
        }
    }
}

// ------------------------------------------------------------ model states ---

@Composable
private fun Centered(content: @Composable ColumnScope.() -> Unit) = Column(
    Modifier.fillMaxSize().padding(28.dp),
    verticalArrangement = Arrangement.Center,
    horizontalAlignment = Alignment.CenterHorizontally,
    content = content,
)

@Composable
private fun ModelSetup(ui: ChatUiState, vm: ChatViewModel) {
    val settings = ui.settings
    val models = settings?.models.orEmpty()
    val catalog = settings?.catalog.orEmpty()
    val progress = ui.modelProgress
    val importing = ui.modelBusy == ModelBusy.Importing
    val busy = ui.modelBusy != ModelBusy.Idle

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let(vm::importModel)
    }
    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 22.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Surface(shape = CircleShape, color = MaterialTheme.colorScheme.primary, modifier = Modifier.size(56.dp)) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    Icons.Outlined.AutoAwesome,
                    contentDescription = null,
                    modifier = Modifier.size(24.dp),
                    tint = MaterialTheme.colorScheme.onPrimary,
                )
            }
        }
        Spacer(Modifier.height(16.dp))
        Text("Choose a model to begin", style = MaterialTheme.typography.headlineSmall, textAlign = TextAlign.Center)
        Spacer(Modifier.height(6.dp))
        Text(
            "Download a recommended model with one tap, or import your own .litertlm / .gguf file. Everything runs on this phone.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        if (ui.error != null) {
            Spacer(Modifier.height(10.dp))
            Text(
                ui.error,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
                textAlign = TextAlign.Center,
            )
        }
        if (ui.notice != null) {
            Spacer(Modifier.height(10.dp))
            Text(
                ui.notice,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
        }
        if (importing) {
            Spacer(Modifier.height(14.dp))
            LinearProgressIndicator(
                progress = { (progress ?: 0f).coerceIn(0f, 1f) },
                modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(4.dp)),
            )
            Spacer(Modifier.height(6.dp))
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "Importing ${((progress ?: 0f) * 100).toInt()}%",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
                TextButton(onClick = vm::cancelModelTask) { Text("Cancel") }
            }
        }

        if (models.isNotEmpty()) {
            Spacer(Modifier.height(18.dp))
            Text(
                "Your models",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(8.dp))
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                models.forEach { m ->
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = if (m.active) MaterialTheme.colorScheme.surfaceContainerHigh else MaterialTheme.colorScheme.surfaceContainerLow,
                        border = BorderStroke(
                            1.dp,
                            if (m.active) MaterialTheme.colorScheme.primary.copy(alpha = 0.5f)
                            else MaterialTheme.colorScheme.outlineVariant,
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .clickable(enabled = !busy) { vm.selectModel(m.id) },
                    ) {
                        Row(
                            Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(
                                    m.name,
                                    style = MaterialTheme.typography.bodySmall,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    "${m.format.label} · ${m.sizeText}" + if (m.active) " · Active" else "",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (m.active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                )
                            }
                            if (m.active) {
                                Icon(
                                    Icons.Outlined.Check,
                                    contentDescription = "Active model",
                                    modifier = Modifier.size(18.dp),
                                    tint = MaterialTheme.colorScheme.primary,
                                )
                            }
                        }
                    }
                }
            }
        }

        Spacer(Modifier.height(18.dp))
        if (catalog.isNotEmpty()) {
            RecommendedModelsSection(
                catalog = catalog,
                modelBusy = ui.modelBusy,
                modelProgress = ui.modelProgress,
                onDownload = vm::downloadRecommended,
                onUse = vm::selectModel,
                onCancel = vm::cancelModelTask,
            )
        } else {
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(4.dp)))
        }

        Spacer(Modifier.height(16.dp))
        OutlinedButton(
            onClick = { picker.launch(arrayOf("*/*")) },
            enabled = !busy,
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Icon(Icons.Outlined.FolderOpen, contentDescription = null, modifier = Modifier.size(17.dp))
            Spacer(Modifier.width(8.dp))
            Text("Import model file (.litertlm / .gguf)")
        }
        Spacer(Modifier.height(12.dp))
        Text(
            "Added models stay on this phone so you can switch back anytime from Settings.",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.8f),
            textAlign = TextAlign.Center,
        )
    }
}

@Composable
private fun LoadingState() = Centered {
    CircularProgressIndicator(strokeWidth = 2.5.dp, modifier = Modifier.size(28.dp))
    Spacer(Modifier.height(16.dp))
    Text("Loading model…", style = MaterialTheme.typography.titleSmall)
    Spacer(Modifier.height(4.dp))
    Text(
        "First start can take a few seconds.",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
private fun ErrorState(message: String?, onRetry: () -> Unit, onChooseAnother: () -> Unit) = Centered {
    Text("Couldn't start", style = MaterialTheme.typography.titleMedium)
    Spacer(Modifier.height(8.dp))
    Text(
        message ?: "Something went wrong while loading the model.",
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = TextAlign.Center,
    )
    Spacer(Modifier.height(18.dp))
    Button(onClick = onRetry, shape = RoundedCornerShape(14.dp)) { Text("Retry") }
    Spacer(Modifier.height(4.dp))
    TextButton(onClick = onChooseAnother) { Text("Choose another model") }
}
