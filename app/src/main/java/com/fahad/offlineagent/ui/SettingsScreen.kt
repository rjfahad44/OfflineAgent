package com.fahad.offlineagent.ui

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.draw.clip
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.fahad.offlineagent.agent.ModelCapabilities
import com.fahad.offlineagent.data.AppStats
import com.fahad.offlineagent.data.DeviceStats
import com.fahad.offlineagent.data.ModelFormat
import com.fahad.offlineagent.data.ThemeMode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

@Composable
fun SettingsScreen(
    settings: SettingsUi,
    capabilities: ModelCapabilities,
    voiceAvailable: Boolean,
    modelBusy: ModelBusy,
    modelProgress: Float?,
    modelLoaded: Boolean,
    notice: String?,
    error: String?,
    onThemeChange: (ThemeMode) -> Unit,
    onSpeakRepliesChange: (Boolean) -> Unit,
    onSave: (temperature: Float, topK: Int, topP: Float, prompt: String, contextSize: Int) -> Unit,
    onRestorePrompt: () -> Unit,
    onClearHistory: () -> Unit,
    onImportModel: (Uri) -> Unit,
    onDownloadModel: (String, ModelFormat) -> Unit,
    onDownloadRecommended: (String) -> Unit,
    onCancelModel: () -> Unit,
    onDeleteModel: (String) -> Unit,
    onLoadModel: () -> Unit,
    onSelectModel: (String) -> Unit,
    onAttachMmproj: (Uri) -> Unit,
    onRemoveMmproj: () -> Unit,
    onMemoryEnabledChange: (Boolean) -> Unit,
    onClearMemories: () -> Unit,
) {
    var temp by remember(settings) { mutableFloatStateOf(settings.temperature) }
    var topK by remember(settings) { mutableIntStateOf(settings.topK) }
    var topP by remember(settings) { mutableFloatStateOf(settings.topP) }
    var prompt by remember(settings) { mutableStateOf(settings.customPrompt ?: "") }
    var contextSize by remember(settings) { mutableIntStateOf(settings.contextSize) }

    var confirmClear by remember { mutableStateOf(false) }
    var deleteTarget by remember { mutableStateOf<ModelItemUi?>(null) }
    var showDownload by remember { mutableStateOf(false) }

    val importPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let(onImportModel)
    }
    val mmprojPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let(onAttachMmproj)
    }

    val dirty = temp != settings.temperature ||
        topK != settings.topK ||
        topP != settings.topP ||
        prompt != (settings.customPrompt ?: "") ||
        contextSize != settings.contextSize

    Column(Modifier.fillMaxSize()) {
        Column(
            Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp)
                .padding(top = 12.dp, bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            if (notice != null || error != null) {
                InfoBanner(text = error ?: notice!!, isError = error != null)
            }

            // ---- Appearance ---------------------------------------------
            Section("Appearance") {
                Text(
                    "Follow the system, or force a theme. Applies immediately.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ThemeMode.entries.forEach { mode ->
                        FilterChip(
                            selected = settings.theme == mode,
                            onClick = { onThemeChange(mode) },
                            label = {
                                Text(
                                    when (mode) {
                                        ThemeMode.System -> "System"
                                        ThemeMode.Light -> "Light"
                                        ThemeMode.Dark -> "Dark"
                                    }
                                )
                            },
                            shape = RoundedCornerShape(10.dp),
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = MaterialTheme.colorScheme.primary,
                                selectedLabelColor = MaterialTheme.colorScheme.onPrimary,
                            ),
                        )
                    }
                }
            }

            // ---- Model management ---------------------------------------
            Section("Model") {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            if (settings.modelBytes > 0) settings.modelInfo else "No model installed",
                            style = MaterialTheme.typography.bodyMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            when {
                                modelBusy == ModelBusy.Downloading -> "Downloading…"
                                modelBusy == ModelBusy.Importing -> "Importing…"
                                modelBusy == ModelBusy.Loading -> "Loading into memory…"
                                modelLoaded -> "Loaded and ready · " +
                                    if (settings.format == ModelFormat.Gguf) "CPU" else "GPU/CPU"
                                settings.modelBytes > 0 -> "Selected, not loaded"
                                else -> "Add a .litertlm or .gguf file to start"
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }

                if (settings.modelBytes > 0) {
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                "Input capabilities",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.weight(1f),
                            )
                            Text(
                                capabilities.label,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                        Text(
                            capabilities.detail,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }

                if (settings.format == ModelFormat.Gguf && settings.modelBytes > 0) {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.surfaceContainer,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    ) {
                        Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(
                                "Vision projector (mmproj)",
                                style = MaterialTheme.typography.bodySmall,
                            )
                            Text(
                                if (settings.mmprojName != null) {
                                    "Attached: ${settings.mmprojName}. Image input is enabled for this GGUF model."
                                } else {
                                    "Not attached. Attach the mmproj file from the same model repository to enable image input."
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedButton(
                                    onClick = { mmprojPicker.launch(arrayOf("*/*")) },
                                    shape = RoundedCornerShape(10.dp),
                                    enabled = modelBusy == ModelBusy.Idle,
                                ) {
                                    Text(if (settings.mmprojName == null) "Attach mmproj" else "Replace mmproj")
                                }
                                if (settings.mmprojName != null) {
                                    TextButton(
                                        onClick = onRemoveMmproj,
                                        enabled = modelBusy == ModelBusy.Idle,
                                        colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
                                    ) { Text("Remove") }
                                }
                            }
                        }
                    }
                }

                if (settings.models.isNotEmpty()) {
                    Text(
                        "Added models",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        settings.models.forEach { model ->
                            ModelItemRow(
                                model = model,
                                canSelect = modelBusy == ModelBusy.Idle || modelBusy == ModelBusy.Loading,
                                canDelete = modelBusy == ModelBusy.Idle,
                                onSelect = { onSelectModel(model.id) },
                                onDelete = { deleteTarget = model },
                            )
                        }
                    }
                } else {
                    Text(
                        "No models added yet. Download a recommended model or import a file below.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                if (settings.catalog.isNotEmpty()) {
                    RecommendedModelsSection(
                        catalog = settings.catalog,
                        modelBusy = modelBusy,
                        modelProgress = modelProgress,
                        onDownload = onDownloadRecommended,
                        onUse = onSelectModel,
                        onCancel = onCancelModel,
                    )
                }

                if (modelBusy != ModelBusy.Idle) {
                    val p = modelProgress
                    if (p != null) {
                        LinearProgressIndicator(
                            progress = { p },
                            modifier = Modifier.fillMaxWidth(),
                        )
                    } else {
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    }
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            when {
                                modelBusy == ModelBusy.Downloading -> "Download ${((modelProgress ?: 0f) * 100).toInt()}%"
                                modelBusy == ModelBusy.Importing -> "Copying ${((modelProgress ?: 0f) * 100).toInt()}%"
                                else -> "Preparing model…"
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.weight(1f),
                        )
                        if (modelBusy != ModelBusy.Loading) {
                            TextButton(onClick = onCancelModel) { Text("Cancel") }
                        }
                    }
                }

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (settings.modelBytes > 0 && !modelLoaded && modelBusy == ModelBusy.Idle) {
                        OutlinedButton(
                            onClick = onLoadModel,
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.weight(1f),
                        ) {
                            Icon(Icons.Outlined.PlayArrow, contentDescription = null, modifier = Modifier.size(17.dp))
                            Spacer(Modifier.size(6.dp))
                            Text("Load")
                        }
                    }
                    OutlinedButton(
                        onClick = { importPicker.launch(arrayOf("*/*")) },
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.weight(1f),
                        enabled = modelBusy == ModelBusy.Idle,
                    ) {
                        Icon(Icons.Outlined.FolderOpen, contentDescription = null, modifier = Modifier.size(17.dp))
                        Spacer(Modifier.size(6.dp))
                        Text("Import")
                    }
                    OutlinedButton(
                        onClick = { showDownload = true },
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.weight(1f),
                        enabled = modelBusy == ModelBusy.Idle,
                    ) {
                        Icon(Icons.Outlined.Download, contentDescription = null, modifier = Modifier.size(17.dp))
                        Spacer(Modifier.size(6.dp))
                        Text("Download")
                    }
                }

                Text(
                    "Added models stay on this phone so you can switch back anytime. Downloads need a direct .litertlm or .gguf link (Hugging Face → Files → copy link); inference itself never uses the network.",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            // ---- Generation ---------------------------------------------
            Section("Generation") {
                Text(
                    "Lower temperature is more focused, higher is more creative.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                SliderRow("Temperature", "%.2f".format(temp)) {
                    Slider(value = temp, onValueChange = { temp = it }, valueRange = 0f..1f)
                }
                SliderRow("Top-K", topK.toString()) {
                    Slider(value = topK.toFloat(), onValueChange = { topK = it.toInt() }, valueRange = 1f..100f)
                }
                SliderRow("Top-P", "%.2f".format(topP)) {
                    Slider(value = topP, onValueChange = { topP = it }, valueRange = 0.1f..1f)
                }
                if (settings.contextAdjustable && settings.contextMax > settings.contextMin) {
                    val min = settings.contextMin
                    val max = settings.contextMax
                    val step = settings.contextStep.coerceAtLeast(1)
                    SliderRow("Context size", "$contextSize tokens") {
                        Slider(
                            value = contextSize.toFloat(),
                            onValueChange = { raw ->
                                val rounded = raw.roundToInt()
                                val snapped = min + ((rounded - min + step / 2) / step) * step
                                contextSize = snapped.coerceIn(min, max)
                            },
                            valueRange = min.toFloat()..max.toFloat(),
                        )
                    }
                    Text(
                        "Up to $max tokens for ${settings.format.label}. A larger window remembers more of the chat but uses more RAM; applied when saved.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    SliderRow("Context size", "$contextSize tokens (fixed)") {}
                }
            }

            // ---- System prompt ------------------------------------------
            Section("System prompt") {
                Text(
                    "Instructions the model always follows. Leave empty to use the built-in prompt optimised for offline models.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedTextField(
                    value = prompt,
                    onValueChange = { prompt = it },
                    minLines = 5,
                    maxLines = 10,
                    modifier = Modifier.fillMaxWidth(),
                    placeholder = {
                        Text(
                            "Leave empty for the default prompt",
                            style = MaterialTheme.typography.bodySmall,
                            fontFamily = FontFamily.Monospace,
                        )
                    },
                    textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                    shape = RoundedCornerShape(12.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        unfocusedBorderColor = MaterialTheme.colorScheme.outlineVariant,
                        focusedBorderColor = MaterialTheme.colorScheme.outline,
                        unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainer,
                        focusedContainerColor = MaterialTheme.colorScheme.surfaceContainer,
                    ),
                )
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    TextButton(onClick = { onRestorePrompt(); prompt = "" }) { Text("Restore default") }
                }
            }

            // ---- Voice ---------------------------------------------------
            Section("Voice") {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Read replies aloud", style = MaterialTheme.typography.bodyMedium)
                        Text(
                            "Uses the phone's on-device text-to-speech engine.",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Switch(
                        checked = settings.speakReplies,
                        onCheckedChange = onSpeakRepliesChange,
                    )
                }
                Text(
                    if (voiceAvailable) {
                        "Voice input: tap the microphone in the chat box to dictate with the phone's speech recognizer. " +
                            "Works with any text model."
                    } else {
                        "Voice input: no speech recognizer is installed on this device. " +
                            "Install one from the system settings to dictate."
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            // ---- Memory --------------------------------------------------
            Section("Memory") {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Remember across chats", style = MaterialTheme.typography.bodyMedium)
                        Text(
                            if (settings.memoryCount > 0) {
                                "${settings.memoryCount} fact${if (settings.memoryCount == 1) "" else "s"} remembered from your conversations. Stored only on this phone."
                            } else {
                                "Facts you share (name, preferences, people…) are remembered so new chats keep your context."
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Switch(
                        checked = settings.memoryEnabled,
                        onCheckedChange = onMemoryEnabledChange,
                    )
                }
                if (settings.memoryCount > 0) {
                    TextButton(
                        onClick = onClearMemories,
                        colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
                    ) { Text("Clear remembered facts") }
                }
            }

            // ---- Performance --------------------------------------------
            PerformanceSection()

            // ---- Data ----------------------------------------------------
            Section("Data") {
                Text(
                    "Chats and notes are stored only on this phone.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                TextButton(
                    onClick = { confirmClear = true },
                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
                ) { Text("Clear all chat history") }
            }

            Spacer(Modifier.height(2.dp))
            Text(
                "Offline Agent 1.0 · LiteRT-LM / GGUF",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.fillMaxWidth(),
            )
        }

        AnimatedVisibility(visible = dirty) {
            Surface(color = MaterialTheme.colorScheme.surfaceContainer, tonalElevation = 0.dp) {
                Button(
                    onClick = { onSave(temp, topK, topP, prompt, contextSize) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .navigationBarsPadding()
                        .padding(16.dp),
                    shape = RoundedCornerShape(14.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.primary,
                        contentColor = MaterialTheme.colorScheme.onPrimary,
                    ),
                ) { Text("Save and apply") }
            }
        }
    }

    if (showDownload) {
        DownloadDialog(
            initialFormat = settings.format,
            onDismiss = { showDownload = false },
            onStart = { url, format -> showDownload = false; onDownloadModel(url, format) },
        )
    }

    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            title = { Text("Clear chat history?") },
            text = { Text("All saved chats will be deleted from this device. Notes are kept. This cannot be undone.") },
            confirmButton = {
                TextButton(
                    onClick = { confirmClear = false; onClearHistory() },
                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
                ) { Text("Clear") }
            },
            dismissButton = { TextButton(onClick = { confirmClear = false }) { Text("Cancel") } },
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        )
    }

    deleteTarget?.let { target ->
        AlertDialog(
            onDismissRequest = { deleteTarget = null },
            title = { Text("Delete model?") },
            text = {
                Text(
                    if (target.active) {
                        "The model file ${target.name} (${target.sizeText}) is removed from this phone. " +
                            "Chats and notes are kept, but the assistant stops working until another model is loaded or added."
                    } else {
                        "The model file ${target.name} (${target.sizeText}) is removed from this phone."
                    }
                )
            },
            confirmButton = {
                TextButton(
                    onClick = { deleteTarget = null; onDeleteModel(target.id) },
                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
                ) { Text("Delete") }
            },
            dismissButton = { TextButton(onClick = { deleteTarget = null }) { Text("Cancel") } },
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        )
    }
}

@Composable
private fun ModelItemRow(
    model: ModelItemUi,
    canSelect: Boolean,
    canDelete: Boolean,
    onSelect: () -> Unit,
    onDelete: () -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(
                if (model.active) MaterialTheme.colorScheme.surfaceContainerHigh
                else Color.Transparent
            )
            .clickable(enabled = canSelect && !model.active, onClick = onSelect)
            .padding(start = 10.dp, end = 2.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                model.name,
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                "${model.format.label} · ${model.sizeText}" + if (model.active) " · Active" else "",
                style = MaterialTheme.typography.labelSmall,
                color = if (model.active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        IconButton(
            onClick = onDelete,
            enabled = canDelete,
            modifier = Modifier.size(32.dp),
        ) {
            Icon(
                Icons.Outlined.Delete,
                contentDescription = "Delete ${model.name}",
                modifier = Modifier.size(16.dp),
                tint = MaterialTheme.colorScheme.error,
            )
        }
    }
}

@Composable
private fun PerformanceSection() {
    val context = LocalContext.current
    var stats by remember { mutableStateOf<AppStats?>(null) }

    // Poll only while the settings screen is on screen.
    LaunchedEffect(Unit) {
        while (isActive) {
            stats = withContext(Dispatchers.IO) { DeviceStats.read(context) }
            delay(2000)
        }
    }

    val s = stats
    Section("Performance") {
        Text(
            "Live usage of this app on the device.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        StatBar(
            label = "App RAM",
            value = if (s == null) "…" else DeviceStats.humanMb(s.appRamMb),
            fraction = if (s == null || s.deviceRamTotalMb == 0L) 0f
            else (s.appRamMb.toFloat() / s.deviceRamTotalMb).coerceIn(0f, 1f),
            detail = if (s == null) "" else "of ${DeviceStats.humanMb(s.deviceRamTotalMb)} total · ${DeviceStats.humanMb(s.deviceRamAvailableMb)} free",
        )
        StatBar(
            label = "App storage",
            value = if (s == null) "…" else DeviceStats.humanMb(s.appDataMb),
            fraction = if (s == null || s.deviceFreeMb + s.appDataMb == 0L) 0f
            else (s.appDataMb.toFloat() / (s.appDataMb + s.deviceFreeMb)).coerceIn(0f, 1f),
            detail = if (s == null) "" else "model ${DeviceStats.humanMb(s.modelMb)} · ${DeviceStats.humanMb(s.deviceFreeMb)} free on device",
        )
    }
}

@Composable
private fun StatBar(label: String, value: String, fraction: Float, detail: String) {
    Column {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(label, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
            Text(value, style = MaterialTheme.typography.labelMedium)
        }
        Spacer(Modifier.height(7.dp))
        Box(
            Modifier
                .fillMaxWidth()
                .height(6.dp)
                .clip(RoundedCornerShape(3.dp))
                .background(MaterialTheme.colorScheme.surfaceContainerHighest)
        ) {
            Box(
                Modifier
                    .fillMaxWidth(fraction.coerceIn(0f, 1f))
                    .fillMaxHeight()
                    .clip(RoundedCornerShape(3.dp))
                    .background(MaterialTheme.colorScheme.primary)
            )
        }
        if (detail.isNotBlank()) {
            Spacer(Modifier.height(4.dp))
            Text(
                detail,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun DownloadDialog(
    initialFormat: ModelFormat,
    onDismiss: () -> Unit,
    onStart: (String, ModelFormat) -> Unit,
) {
    var url by remember { mutableStateOf("") }
    var format by remember { mutableStateOf(initialFormat) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Download a model") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ModelFormat.entries.forEach { f ->
                        FilterChip(
                            selected = format == f,
                            onClick = { format = f },
                            label = { Text(f.label) },
                            shape = RoundedCornerShape(10.dp),
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = MaterialTheme.colorScheme.primary,
                                selectedLabelColor = MaterialTheme.colorScheme.onPrimary,
                            ),
                        )
                    }
                }
                Text(
                    "Paste a direct link to a ${format.extension} file. On Hugging Face: open the model → Files → copy the file link.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedTextField(
                    value = url,
                    onValueChange = { url = it },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    placeholder = { Text("https://…/model${format.extension}", style = MaterialTheme.typography.bodySmall) },
                    textStyle = MaterialTheme.typography.bodySmall,
                    shape = RoundedCornerShape(12.dp),
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onStart(url, format) },
                enabled = url.trim().startsWith("http"),
            ) { Text("Download") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
    )
}

@Composable
private fun InfoBanner(text: String, isError: Boolean) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = if (isError) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.tertiaryContainer,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Text(
            text,
            style = MaterialTheme.typography.bodySmall,
            color = if (isError) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.onTertiaryContainer,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
        )
    }
}

@Composable
private fun Section(title: String, content: @Composable ColumnScope.() -> Unit) {
    Column {
        Text(
            title,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(start = 4.dp, bottom = 6.dp),
        )
        Surface(
            shape = RoundedCornerShape(16.dp),
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp), content = content)
        }
    }
}

@Composable
private fun SliderRow(label: String, value: String, slider: @Composable () -> Unit) {
    Column {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(label, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
            Text(
                value,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        slider()
    }
}
