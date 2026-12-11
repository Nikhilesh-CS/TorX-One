package com.torxone.app.ui.components

import android.content.ActivityNotFoundException
import android.content.Context
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.torxone.app.data.entity.ConversationAppearanceEntity
import com.torxone.app.ui.appearance.AppearanceCodec
import com.torxone.app.ui.appearance.ChatAppearance
import com.torxone.app.ui.appearance.ChatAppearanceRepository
import com.torxone.app.ui.appearance.ResolvedChatAppearance
import com.torxone.app.ui.appearance.WallpaperAccentAnalysis
import com.torxone.app.ui.appearance.WallpaperAssetStorage
import com.torxone.app.ui.appearance.analyzeCropAccent
import com.torxone.app.ui.appearance.wallpaperCrop
import com.torxone.app.ui.theme.TorXAccent
import com.torxone.app.ui.theme.torXBrandColorScheme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun ChatAppearanceSheet(
    repository: ChatAppearanceRepository,
    conversationId: String? = null,
    legacy: ConversationAppearanceEntity? = null,
    legacyFlow: Flow<ConversationAppearanceEntity?>? = null,
    sharedCurrent: Flow<ResolvedChatAppearance?>? = null,
    onSharedSave: (suspend (ChatAppearance) -> Unit)? = null,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val storage = remember(context) { WallpaperAssetStorage(context) }
    val currentFlow = remember(repository, conversationId, legacy, legacyFlow, sharedCurrent) {
        if (conversationId == null) repository.observeDefault().map { ResolvedChatAppearance(it, false) }
        else repository.observeConversation(conversationId, legacyFlow ?: flowOf(legacy), sharedCurrent ?: flowOf(null))
    }
    val current by currentFlow.collectAsState(initial = null)
    val defaultAppearance by repository.observeDefault().collectAsState(initial = ChatAppearance())

    var initialized by rememberSaveable { mutableStateOf(false) }
    var draftJson by rememberSaveable { mutableStateOf(AppearanceCodec.encode(ChatAppearance())) }
    var draft by remember(draftJson) { mutableStateOf(AppearanceCodec.decode(draftJson)) }
    fun updateDraft(updated: ChatAppearance) {
        val norm = updated.normalized()
        draft = norm
        draftJson = AppearanceCodec.encode(norm)
    }

    var inherit by rememberSaveable { mutableStateOf(false) }
    var customizeExpanded by rememberSaveable { mutableStateOf(false) }
    var previewThemeChoice by rememberSaveable { mutableStateOf("APP") } // APP | LIGHT | DARK
    var scenarioName by rememberSaveable { mutableStateOf(PreviewScenarioState.CONVERSATION.name) }
    var adjustingCrop by rememberSaveable { mutableStateOf(false) }
    var keepExistingAccent by rememberSaveable { mutableStateOf(false) }

    var confirmShare by remember { mutableStateOf(false) }
    var confirmDiscardBack by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    var importing by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var previewAspect by remember { mutableFloatStateOf(16f / 10f) }
    var photoAnalysis by remember { mutableStateOf<WallpaperAccentAnalysis?>(null) }

    val pendingAssets = rememberSaveable(
        saver = listSaver(save = { it.toList() }, restore = { mutableStateListOf<String>().apply { addAll(it) } })
    ) { mutableStateListOf<String>() }

    val scope = rememberCoroutineScope()

    LaunchedEffect(current) {
        val loaded = current ?: return@LaunchedEffect
        if (!initialized) {
            updateDraft(loaded.config)
            inherit = loaded.inheritsDefault
            initialized = true
        }
    }

    val savedBaseline = current?.config ?: defaultAppearance
    val shownDraft = if (inherit && conversationId != null) defaultAppearance else draft
    val hasUnsavedChanges = initialized && (
        draft.normalized() != savedBaseline.normalized() ||
            inherit != (current?.inheritsDefault ?: false) ||
            pendingAssets.isNotEmpty()
        )
    val canReset = if (conversationId != null) {
        !inherit || draft.normalized() != defaultAppearance.normalized()
    } else {
        draft.normalized() != ChatAppearance()
    }

    val systemMotionReduced = remember(context) { isAnimatorScaleZero(context) }

    // Live debounced on-device color extraction from visible crop
    LaunchedEffect(
        shownDraft.wallpaperType,
        shownDraft.wallpaperAssetId,
        shownDraft.photoZoom,
        shownDraft.photoPanX,
        shownDraft.photoPanY,
        previewAspect
    ) {
        val assetId = shownDraft.wallpaperAssetId
        if (shownDraft.wallpaperType != "PHOTO" || assetId == null) {
            photoAnalysis = null
            return@LaunchedEffect
        }
        delay(120)
        val analysis = try {
            storage.analyzeCropAccent(assetId, shownDraft.wallpaperCrop(), previewAspect)
        } catch (c: CancellationException) {
            throw c
        } catch (_: Exception) {
            null
        }
        photoAnalysis = analysis
        if (analysis != null && !keepExistingAccent && draft.photoAccentId != analysis.primaryAccent.name && draft.accentId == null) {
            updateDraft(draft.copy(photoAccentId = analysis.primaryAccent.name))
        }
    }

    fun cleanupTempAssets(exceptAssetId: String? = null) {
        val iterator = pendingAssets.listIterator()
        while (iterator.hasNext()) {
            val id = iterator.next()
            if (id != exceptAssetId) {
                try {
                    storage.delete(id)
                } catch (_: Exception) { /* Cleaned lazily later */ }
                iterator.remove()
            }
        }
    }

    fun cancelAndDismiss() {
        if (saving) return
        cleanupTempAssets()
        onDismiss()
    }

    fun handlePickedUri(uri: Uri?) {
        if (uri == null || saving || importing) return
        importing = true
        error = null
        keepExistingAccent = false
        scope.launch {
            try {
                val id = storage.importPhoto(uri)
                val analysis = storage.analyzeCropAccent(id, ChatAppearance().wallpaperCrop(), previewAspect)
                val recommendedDim = analysis?.recommendedDim ?: draft.dim
                val suggestedAccent = analysis?.primaryAccent?.name
                pendingAssets.add(id)
                inherit = false
                adjustingCrop = true
                photoAnalysis = analysis
                updateDraft(
                    draft.copy(
                        wallpaperType = "PHOTO",
                        wallpaperAssetId = id,
                        photoZoom = 1f,
                        photoPanX = 0f,
                        photoPanY = 0f,
                        dim = recommendedDim,
                        accentId = null,
                        photoAccentId = suggestedAccent
                    )
                )
            } catch (c: CancellationException) {
                throw c
            } catch (failure: Exception) {
                error = failure.message ?: "Unable to open selected photo. Your current theme was kept."
            } finally {
                importing = false
            }
        }
    }

    val visualMediaPicker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        handlePickedUri(uri)
    }
    val legacyPicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        handlePickedUri(uri)
    }

    fun launchPhotoPicker() {
        if (saving || importing) return
        try {
            visualMediaPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
        } catch (_: ActivityNotFoundException) {
            legacyPicker.launch("image/*")
        }
    }

    fun apply(share: Boolean) {
        if (!initialized || saving || importing) return
        val shareAction = onSharedSave
        if (share && (conversationId == null || shareAction == null)) return
        val useDefault = inherit
        val configToSave = if (useDefault && conversationId != null) defaultAppearance else draft.normalized()
        saving = true
        error = null
        scope.launch {
            try {
                when {
                    share && conversationId != null && shareAction != null -> {
                        shareAction(configToSave)
                        try {
                            repository.followShared(conversationId)
                        } catch (c: CancellationException) {
                            throw c
                        } catch (_: Exception) {
                            android.util.Log.w("ChatAppearance", "Local shared-theme preference update deferred")
                        }
                    }
                    conversationId == null -> repository.setDefault(configToSave)
                    useDefault -> repository.useDefault(conversationId)
                    else -> repository.setOverride(conversationId, configToSave)
                }
                try {
                    cleanupTempAssets(exceptAssetId = configToSave.wallpaperAssetId)
                    pendingAssets.remove(configToSave.wallpaperAssetId)
                    repository.cleanUnusedAssets()
                } catch (c: CancellationException) {
                    throw c
                } catch (_: Exception) {
                    // Saved appearance remains intact even if deferred cleanup waits.
                }
                onDismiss()
            } catch (c: CancellationException) {
                throw c
            } catch (failure: Exception) {
                error = failure.message ?: "Unable to save appearance"
            } finally {
                saving = false
            }
        }
    }

    val enabled = initialized && !saving && !importing
    val appColorScheme = MaterialTheme.colorScheme
    val appIsDark = appColorScheme.background.luminance() < 0.5f
    val previewIsDark = when (previewThemeChoice) {
        "DARK" -> true
        "LIGHT" -> false
        else -> appIsDark
    }
    val previewColorScheme = when {
        previewThemeChoice == "APP" -> appColorScheme
        previewIsDark == appIsDark -> appColorScheme
        else -> torXBrandColorScheme(dark = previewIsDark)
    }
    val scenario = PreviewScenarioState.entries.find { it.name == scenarioName } ?: PreviewScenarioState.CONVERSATION

    Dialog(
        onDismissRequest = {
            if (!saving) {
                if (hasUnsavedChanges) confirmDiscardBack = true else cancelAndDismiss()
            }
        },
        properties = DialogProperties(usePlatformDefaultWidth = false, dismissOnClickOutside = false)
    ) {
        Scaffold(
            topBar = {
                TopAppBar(
                    title = {
                        Column {
                            Text(if (conversationId == null) "Default chat appearance" else "Chat appearance")
                            Text(
                                text = "Preview updates stay local until applied",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    },
                    navigationIcon = {
                        IconButton(enabled = !saving, onClick = { cancelAndDismiss() }) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Cancel appearance changes")
                        }
                    },
                    actions = {
                        TextButton(
                            enabled = enabled && canReset,
                            onClick = {
                                adjustingCrop = false
                                photoAnalysis = null
                                keepExistingAccent = false
                                if (conversationId != null) {
                                    inherit = true
                                    updateDraft(defaultAppearance)
                                } else {
                                    updateDraft(ChatAppearance())
                                }
                            }
                        ) {
                            Text("Reset")
                        }
                    }
                )
            },
            bottomBar = {
                Surface(
                    tonalElevation = 3.dp,
                    shadowElevation = 6.dp
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .navigationBarsPadding()
                            .imePadding()
                    ) {
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 10.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            OutlinedButton(
                                enabled = !saving,
                                onClick = { cancelAndDismiss() },
                                modifier = Modifier.heightIn(min = 48.dp)
                            ) {
                                Text("Cancel")
                            }
                            Spacer(Modifier.weight(1f))
                            Button(
                                enabled = enabled,
                                onClick = { apply(share = false) },
                                modifier = Modifier.heightIn(min = 48.dp)
                            ) {
                                Text(if (saving) "Saving…" else "Apply")
                            }
                        }
                    }
                }
            },
            contentWindowInsets = WindowInsets.safeDrawing
        ) { innerPadding ->
            BoxWithConstraints(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
            ) {
                val twoPane = maxWidth >= 600.dp && maxWidth > maxHeight

                @Composable
                fun PreviewColumnContent(modifier: Modifier = Modifier) {
                    Column(
                        modifier = modifier,
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        if (error != null) {
                            Surface(
                                color = MaterialTheme.colorScheme.errorContainer,
                                shape = RoundedCornerShape(12.dp),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text(
                                    text = error.orEmpty(),
                                    color = MaterialTheme.colorScheme.onErrorContainer,
                                    style = MaterialTheme.typography.bodySmall,
                                    modifier = Modifier.padding(12.dp)
                                )
                            }
                        }
                        if (importing) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                modifier = Modifier.padding(horizontal = 4.dp)
                            ) {
                                CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                                Text("Preparing wallpaper privately on device…", style = MaterialTheme.typography.bodySmall)
                            }
                        }

                        MaterialTheme(colorScheme = previewColorScheme) {
                            ChatThemePreview(
                                config = shownDraft,
                                modifier = Modifier.fillMaxWidth(),
                                scenarioState = scenario,
                                scrollEnabled = !adjustingCrop,
                                compactViewport = !twoPane
                            ) { aspect ->
                                previewAspect = aspect
                                if (shownDraft.wallpaperType == "PHOTO" && adjustingCrop) {
                                    Box(
                                        modifier = Modifier
                                            .fillMaxSize()
                                            .border(2.dp, previewColorScheme.primary.copy(alpha = 0.7f))
                                            .pointerInput(shownDraft.wallpaperAssetId) {
                                                detectTransformGestures { _, pan, zoomChange, _ ->
                                                    inherit = false
                                                    val nextZoom = (draft.photoZoom * zoomChange).coerceIn(1f, 4f)
                                                    val sensitivity = 2f / size.width.coerceAtLeast(1).toFloat()
                                                    val nextX = (draft.photoPanX + pan.x * sensitivity).coerceIn(-1f, 1f)
                                                    val nextY = (draft.photoPanY + pan.y * sensitivity).coerceIn(-1f, 1f)
                                                    updateDraft(
                                                        draft.copy(
                                                            photoZoom = nextZoom,
                                                            photoPanX = nextX,
                                                            photoPanY = nextY
                                                        )
                                                    )
                                                }
                                            }
                                    ) {
                                        Surface(
                                            shape = RoundedCornerShape(14.dp),
                                            color = Color.Black.copy(alpha = 0.65f),
                                            modifier = Modifier
                                                .align(Alignment.TopCenter)
                                                .padding(8.dp)
                                        ) {
                                            Text(
                                                text = "Drag to move • Pinch to zoom",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = Color.White,
                                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                                            )
                                        }
                                    }
                                }
                            }
                        }

                        // Preview light/dark toggle & sample state switcher
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            listOf("APP" to "App mode", "LIGHT" to "Light", "DARK" to "Dark").forEach { (mode, label) ->
                                FilterChip(
                                    selected = previewThemeChoice == mode,
                                    onClick = { previewThemeChoice = mode },
                                    modifier = Modifier
                                        .heightIn(min = 40.dp)
                                        .semantics { stateDescription = "Preview $label" },
                                    label = { Text(label) }
                                )
                            }
                        }

                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            PreviewScenarioState.entries.forEach { state ->
                                FilterChip(
                                    selected = scenario == state,
                                    onClick = { scenarioName = state.name },
                                    modifier = Modifier.heightIn(min = 36.dp),
                                    label = { Text(state.label, style = MaterialTheme.typography.labelSmall) }
                                )
                            }
                        }

                        if (onSharedSave != null) {
                            Surface(
                                shape = RoundedCornerShape(14.dp),
                                color = MaterialTheme.colorScheme.surfaceContainerLow,
                                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f)),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(
                                    modifier = Modifier.padding(12.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Text(
                                        text = if (shownDraft.wallpaperType == "PHOTO") {
                                            "Sharing sends this theme and wallpaper photo end-to-end encrypted to your contact."
                                        } else {
                                            "Sharing updates this chat theme for both you and your contact."
                                        },
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                    OutlinedButton(
                                        enabled = enabled,
                                        onClick = { confirmShare = true },
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .heightIn(min = 48.dp)
                                    ) {
                                        Text("Share with contact…")
                                    }
                                }
                            }
                        }
                    }
                }

                @Composable
                fun ControlsColumnContent(modifier: Modifier = Modifier) {
                    Column(
                        modifier = modifier,
                        verticalArrangement = Arrangement.spacedBy(14.dp)
                    ) {
                        // Primary Photo action + crop/extracted accent suggestion (visible outside Customize!)
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            OutlinedButton(
                                enabled = enabled,
                                onClick = { launchPhotoPicker() },
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = 48.dp)
                            ) {
                                Icon(Icons.Default.PhotoLibrary, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(8.dp))
                                Text(if (shownDraft.wallpaperType == "PHOTO") "Change photo" else "Choose photo")
                            }
                            if (shownDraft.wallpaperType == "PHOTO") {
                                OutlinedButton(
                                    enabled = enabled,
                                    onClick = { adjustingCrop = !adjustingCrop },
                                    modifier = Modifier.heightIn(min = 48.dp)
                                ) {
                                    Text(if (adjustingCrop) "Done cropping" else "Adjust crop")
                                }
                            }
                        }

                        if (shownDraft.wallpaperType == "PHOTO" && photoAnalysis != null) {
                            val analysis = photoAnalysis!!
                            Surface(
                                shape = RoundedCornerShape(14.dp),
                                color = MaterialTheme.colorScheme.surfaceContainerLow,
                                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f)),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(
                                    modifier = Modifier.padding(12.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Text(
                                        text = "Suggested accent from photo crop",
                                        style = MaterialTheme.typography.labelLarge,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                    FlowRow(
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        verticalArrangement = Arrangement.spacedBy(4.dp)
                                    ) {
                                        analysis.candidates.forEachIndexed { index, accent ->
                                            val argb = if (previewIsDark) accent.darkArgb else accent.lightArgb
                                            val selectedAccent = shownDraft.photoAccentId == accent.name
                                            FilterChip(
                                                selected = selectedAccent,
                                                onClick = {
                                                    inherit = false
                                                    keepExistingAccent = false
                                                    updateDraft(draft.copy(accentId = null, photoAccentId = accent.name))
                                                },
                                                modifier = Modifier.heightIn(min = 48.dp),
                                                label = { Text(if (index == 0) "${accent.label} (Suggested)" else accent.label) },
                                                leadingIcon = {
                                                    Box(
                                                        Modifier
                                                            .size(16.dp)
                                                            .background(Color(argb), CircleShape)
                                                            .border(1.dp, MaterialTheme.colorScheme.outline, CircleShape)
                                                    )
                                                }
                                            )
                                        }
                                        FilterChip(
                                            selected = shownDraft.photoAccentId == null,
                                            onClick = {
                                                inherit = false
                                                keepExistingAccent = true
                                                updateDraft(draft.copy(photoAccentId = null))
                                            },
                                            modifier = Modifier.heightIn(min = 48.dp),
                                            label = { Text("Keep accent") }
                                        )
                                    }
                                }
                            }
                        }

                        // 8-Look Gallery + Style Toggle wrapped in same preview color mode
                        MaterialTheme(colorScheme = previewColorScheme) {
                            ChatThemeGallery(
                                selectedPreset = shownDraft.preset,
                                selectedStyle = shownDraft.style,
                                onSelectLook = { look ->
                                    inherit = false
                                    updateDraft(draft.withStartingLook(look))
                                },
                                onSelectStyle = { style ->
                                    inherit = false
                                    updateDraft(draft.copy(style = style))
                                }
                            )
                        }

                        // Expandable Advanced Customize Panel
                        OutlinedButton(
                            enabled = enabled,
                            onClick = { customizeExpanded = !customizeExpanded },
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                        ) {
                            Icon(Icons.Default.Tune, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text("Customize")
                            Spacer(Modifier.weight(1f))
                            Icon(
                                if (customizeExpanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                                contentDescription = if (customizeExpanded) "Collapse customization" else "Expand customization"
                            )
                        }

                        AnimatedVisibility(visible = customizeExpanded) {
                            ChatAppearanceCustomizeSection(
                                draft = shownDraft,
                                darkTheme = previewIsDark,
                                systemMotionReduced = systemMotionReduced,
                                photoAnalysis = photoAnalysis,
                                onDraftChange = { next ->
                                    inherit = false
                                    if (next.photoAccentId == null && draft.photoAccentId != null && next.wallpaperType == "PHOTO") {
                                        keepExistingAccent = true
                                    } else if (next.photoAccentId != null) {
                                        keepExistingAccent = false
                                    }
                                    updateDraft(next)
                                },
                                onChoosePhoto = { launchPhotoPicker() },
                                onToggleCropAdjust = { adjustingCrop = !adjustingCrop },
                                adjustingCrop = adjustingCrop,
                                onRemovePhoto = {
                                    inherit = false
                                    adjustingCrop = false
                                    photoAnalysis = null
                                    keepExistingAccent = false
                                    updateDraft(
                                        draft.copy(
                                            wallpaperType = "NONE",
                                            wallpaperAssetId = null,
                                            photoAccentId = null,
                                            photoZoom = 1f,
                                            photoPanX = 0f,
                                            photoPanY = 0f
                                        )
                                    )
                                }
                            )
                        }
                    }
                }

                if (twoPane) {
                    Row(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(horizontal = 16.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(16.dp)
                    ) {
                        PreviewColumnContent(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxHeight()
                                .verticalScroll(rememberScrollState())
                        )
                        ControlsColumnContent(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxHeight()
                                .verticalScroll(rememberScrollState())
                        )
                    }
                } else {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .verticalScroll(rememberScrollState())
                            .padding(horizontal = 16.dp, vertical = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(14.dp)
                    ) {
                        PreviewColumnContent()
                        ControlsColumnContent()
                    }
                }
            }
        }
    }

    if (confirmShare) {
        AlertDialog(
            onDismissRequest = { confirmShare = false },
            title = { Text("Apply theme for both?") },
            text = {
                Text(
                    if (shownDraft.wallpaperType == "PHOTO") {
                        "Your contact receives the full wallpaper photo end-to-end encrypted. Your crop controls which part appears in the chat."
                    } else {
                        "This updates the shared chat theme for you and your contact."
                    }
                )
            },
            confirmButton = {
                TextButton(
                    enabled = enabled,
                    onClick = {
                        confirmShare = false
                        apply(share = true)
                    }
                ) {
                    Text("Apply for both")
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmShare = false }) {
                    Text("Cancel")
                }
            }
        )
    }

    if (confirmDiscardBack) {
        AlertDialog(
            onDismissRequest = { confirmDiscardBack = false },
            title = { Text("Discard unsaved changes?") },
            text = { Text("You have preview edits that have not been applied to this chat yet.") },
            confirmButton = {
                TextButton(onClick = {
                    confirmDiscardBack = false
                    cancelAndDismiss()
                }) {
                    Text("Discard")
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmDiscardBack = false }) {
                    Text("Keep editing")
                }
            }
        )
    }
}

private fun isAnimatorScaleZero(context: Context): Boolean = runCatching {
    Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) <= 0f
}.getOrDefault(false)
