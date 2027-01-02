package com.radiome.feature.transceiver.ui

import com.radiome.feature.transceiver.i18n.tr
import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.Email
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.Density
import androidx.compose.runtime.CompositionLocalProvider
import androidx.core.content.ContextCompat
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.radiome.core.protocol.payload.Files
import com.radiome.feature.transceiver.TransceiverViewModel
import com.radiome.feature.transceiver.settings.SettingsRadioStatus
import com.radiome.feature.transceiver.share.HistoryExport
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private enum class Tab(val label: String, val icon: ImageVector) {
    RADIO("Radio", Icons.Filled.Home),
    CHAT("Chat", Icons.Filled.Email),
    MAP("Map", Icons.Filled.LocationOn),
    HISTORY("History", Icons.AutoMirrored.Filled.List),
    SETTINGS("Settings", Icons.Filled.Settings),
}

/** Whole app UI: radio dashboard and composer, history, settings. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun TransceiverApp(
    viewModel: TransceiverViewModel = hiltViewModel(),
    /** The widget or quick-settings tile asked to turn the radio on. */
    startRequested: Boolean = false,
    onStartRequestHandled: () -> Unit = {},
) {
    val radio by viewModel.radio.collectAsStateWithLifecycle()
    val compose by viewModel.compose.collectAsStateWithLifecycle()
    val history by viewModel.historyItems.collectAsStateWithLifecycle()
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val restartPending by viewModel.restartPending.collectAsStateWithLifecycle()
    val linkTest by viewModel.linkTest.collectAsStateWithLifecycle()
    val known by viewModel.knownStations.collectAsStateWithLifecycle()
    val positions by viewModel.positions.collectAsStateWithLifecycle()
    val trails by viewModel.trails.collectAsStateWithLifecycle()
    val groupKey by viewModel.groupKey.collectAsStateWithLifecycle()
    val keyBusy by viewModel.keyBusy.collectAsStateWithLifecycle()
    val now by viewModel.now.collectAsStateWithLifecycle()
    val queue by viewModel.queue.collectAsStateWithLifecycle()
    val pttDevice by viewModel.pttDevice.collectAsStateWithLifecycle()
    val chatThreads by viewModel.chatThreads.collectAsStateWithLifecycle()
    val scheduled by viewModel.scheduled.collectAsStateWithLifecycle()
    val resent by viewModel.resent.collectAsStateWithLifecycle()
    val positionSending by viewModel.positionSending.collectAsStateWithLifecycle()
    val queueActions = remember(viewModel) {
        QueueActions(viewModel::onAutoSpeed, viewModel::queueText, viewModel::queueImage, viewModel::removeQueued, viewModel::scheduleDraft)
    }
    var tab by rememberSaveable { mutableStateOf(Tab.RADIO) }
    var chatToOpen by remember { mutableStateOf<String?>(null) }
    // The station the map keeps centred on, and the picture open full screen. Both live above the tabs.
    var followed by rememberSaveable { mutableStateOf<String?>(null) }
    var openImage by rememberSaveable { mutableStateOf<Long?>(null) }
    val snackbar = remember { SnackbarHostState() }
    val context = LocalContext.current

    LaunchedEffect(viewModel) {
        viewModel.messages.collect { snackbar.showSnackbar(it) }
    }
    val haptics = LocalHapticFeedback.current
    LaunchedEffect(viewModel) {
        viewModel.buzz.collect { haptics.performHapticFeedback(HapticFeedbackType.LongPress) }
    }

    // The request may hold only POST_NOTIFICATIONS, so check the microphone grant itself. Notifications are optional.
    val permissions = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            viewModel.startListening()
        }
    }
    val startListening = {
        val mic = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        val wanted = buildList {
            if (!mic) add(Manifest.permission.RECORD_AUDIO)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
            ) {
                add(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
        if (mic && wanted.isEmpty()) {
            viewModel.startListening()
        } else {
            PermissionPrompts.markAsked(context, wanted)
            permissions.launch(wanted.toTypedArray())
        }
    }
    LaunchedEffect(startRequested) {
        if (startRequested) {
            onStartRequestHandled()
            if (!viewModel.radio.value.running) startListening()
        }
    }
    // Location is asked for only when the user wants to send a position; the map itself needs no permission.
    val locationPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { granted ->
        if (granted.values.any { it }) viewModel.onLocationPermissionGranted()
    }
    val sendPosition = {
        val fine = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
        val coarse = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
        if (fine || coarse) {
            viewModel.sendPositionNow()
        } else {
            locationPermission.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
        }
    }
    val scheduleLocationPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { granted ->
        if (granted.values.none { it }) viewModel.notify(tr("Allow location access to send your position."))
    }
    // "Send my position" with the radio off turns it on and sends once it is running. The wish expires after 30 s,
    // so a refused microphone prompt can't make a later, unrelated radio start send your position.
    var sendWhenRunning by remember { mutableStateOf(false) }
    LaunchedEffect(sendWhenRunning, radio.running) {
        if (!sendWhenRunning) return@LaunchedEffect
        if (radio.running) {
            sendWhenRunning = false
            sendPosition()
        } else {
            delay(30_000)
            sendWhenRunning = false
        }
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        uri?.let { viewModel.onImagePicked(it.toString()) }
    }
    val scope = rememberCoroutineScope()
    val filePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            val picked = FileIo.read(context, uri, Files.MAX_BYTES)
            when {
                picked == null -> viewModel.notify(tr("That file could not be read."))
                picked.bytes == null -> viewModel.onFileTooLarge(picked.size)
                else -> viewModel.attachFile(picked.name, picked.bytes)
            }
        }
    }
    val micForVoice = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) viewModel.startVoiceRecording() else viewModel.notify(tr("Allow the microphone to record a voice note."))
    }
    val voiceActions = remember(viewModel) {
        VoiceActions(
            onRecord = {
                if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                    viewModel.startVoiceRecording()
                } else {
                    micForVoice.launch(Manifest.permission.RECORD_AUDIO)
                }
            },
            onStop = viewModel::stopVoiceRecording,
            onPlay = viewModel::playVoiceDraft,
            onClear = viewModel::clearVoice,
            onSend = viewModel::sendVoice,
            onQueue = viewModel::queueVoice,
        )
    }
    val fileActions = remember(viewModel) {
        FileActions({ filePicker.launch(arrayOf("*/*")) }, viewModel::clearFile, viewModel::sendFile, viewModel::queueFile)
    }
    // Saving: the document picker asks where, then we write this record. Only the id, so it survives the app being killed.
    var pendingSave by rememberSaveable { mutableStateOf<Long?>(null) }
    val saveContract = remember {
        object : ActivityResultContracts.CreateDocument("*/*") {
            override fun createIntent(context: Context, input: String): Intent =
                super.createIntent(context, input).setType(Files.mimeType(input))
        }
    }
    val saver = rememberLauncherForActivityResult(saveContract) { uri ->
        val id = pendingSave
        pendingSave = null
        if (uri != null) scope.launch {
            val bytes = id?.let { viewModel.bytesToSave(it) }
            viewModel.notify(if (bytes != null && FileIo.write(context, uri, bytes)) tr("Saved.") else tr("Could not save the file."))
        }
    }
    val historyActions = HistoryActions(
        onDelete = { viewModel.deleteHistory(it) },
        onPlayVoice = { r -> r.payload?.let(viewModel::playVoice) },
        onShareLog = { FileIo.shareText(context, tr("RadioMe history"), viewModel.historyText()) },
        onSaveLog = {
            pendingSave = TransceiverViewModel.SAVE_LOG
            saver.launch("radiome-history.txt")
        },
        onSave = { r ->
            if (r.payload != null) {
                pendingSave = r.id
                saver.launch(HistoryExport.suggestedName(r))
            }
        },
        onSaveToGallery = { r ->
            r.payload?.let { bytes ->
                scope.launch {
                    val ok = FileIo.saveToGallery(context, HistoryExport.suggestedName(r), "image/webp", displayImageBytes(r.contentType, bytes))
                    viewModel.notify(if (ok) tr("Saved to Pictures/RadioMe.") else tr("Could not save the picture."))
                }
            }
        },
        onResend = viewModel::resend,
        onResendAllFailed = { viewModel.resendAllFailed() },
        onDeleteFailed = { viewModel.deleteFailed() },
        onScheduleText = viewModel::scheduleText,
        onSchedulePosition = { at, repeat ->
            // Ask for location now, while the user is here, rather than fail when it is due.
            val fine = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
            val coarse = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
            viewModel.schedulePosition(at, repeat)
            if (!fine && !coarse) {
                scheduleLocationPermission.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
            }
        },
        onCancelScheduled = viewModel::cancelScheduled,
        onSendScheduledNow = viewModel::sendScheduledNow,
        onOpenImage = { openImage = it.id },
    )

    val pickImage = { picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }
    val chatActions = remember(viewModel) {
        ChatActions(
            onOpen = viewModel::openChat,
            onRead = viewModel::markChatRead,
            onJoinGroup = viewModel::joinGroup,
            onLeaveGroup = viewModel::leaveGroup,
            onStartRadio = startListening,
            onDraftChange = viewModel::onDraftChange,
            onSendText = viewModel::sendText,
            onQuickMessage = viewModel::sendQuickMessage,
            onPickImage = pickImage,
            onImagePreset = viewModel::onImagePresetChange,
            onClearImage = viewModel::clearImage,
            onSendImage = viewModel::sendImage,
            onResend = viewModel::resend,
            onRemoveQueued = viewModel::removeQueued,
        )
    }

    LargeText(settings.largeText) {
        Scaffold(
            bottomBar = {
                NavigationBar {
                    Tab.entries.forEach { t ->
                        NavigationBarItem(
                            selected = tab == t,
                            onClick = { tab = t },
                            icon = { Icon(t.icon, contentDescription = null) },
                            label = { Text(tr(t.label)) },
                        )
                    }
                }
            },
        ) { padding ->
            // The one place that makes room for the tab bar and the keyboard; no tab adds its own.
            Box(Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding).imePadding()) {
                val modifier = Modifier
                when (tab) {
                    Tab.RADIO -> RadioScreen(
                        radio = radio,
                        compose = compose,
                        restartPending = restartPending,
                        onStart = startListening,
                        onStop = viewModel::stopListening,
                        onRestart = viewModel::restartLink,
                        onTestTone = { viewModel.testTone() },
                        onDraftChange = viewModel::onDraftChange,
                        onProfileChange = { viewModel.onProfileChange(it) },
                        onSendText = viewModel::sendText,
                        onPickImage = pickImage,
                        onImagePreset = viewModel::onImagePresetChange,
                        onClearImage = viewModel::clearImage,
                        onSendImage = viewModel::sendImage,
                        onRequestCorrections = { viewModel.requestCorrections(it) },
                        onCancel = { viewModel.cancel(it) },
                        linkTest = linkTest,
                        known = known,
                        quickMessages = settings.quickMessages,
                        onLinkTest = { viewModel.startLinkTest() },
                        onApplyLinkTest = viewModel::applyLinkTestRecommendation,
                        onDismissLinkTest = viewModel::dismissLinkTest,
                        onToChange = viewModel::onToChange,
                        onQuickMessage = viewModel::sendQuickMessage,
                        queue = queue,
                        queueActions = queueActions,
                        fileActions = fileActions,
                        voiceActions = voiceActions,
                        waterfall = if (settings.showWaterfall) viewModel.waterfall else null,
                        modifier = modifier,
                    )
                    Tab.CHAT -> ChatScreen(
                        threads = chatThreads,
                        groups = settings.groups,
                        records = history,
                        transfers = radio.transfers,
                        queue = queue,
                        compose = compose,
                        running = radio.running,
                        quickMessages = settings.quickMessages,
                        now = now,
                        actions = chatActions,
                        queueActions = queueActions,
                        fileActions = fileActions,
                        voiceActions = voiceActions,
                        historyActions = historyActions,
                        modifier = modifier,
                        openPeer = chatToOpen,
                        onOpenPeerHandled = { chatToOpen = null },
                        known = known,
                    )
                    Tab.MAP -> MapScreen(
                        positions = positions,
                        trails = trails,
                        hasKey = groupKey != null,
                        fingerprint = groupKey?.fingerprint,
                        now = now,
                        send = SendPositionUi(
                            radioOn = radio.running,
                            sending = positionSending || sendWhenRunning,
                            autoEveryMin = settings.beaconIntervalMin,
                        ),
                        onSendPosition = {
                            when {
                                groupKey == null -> tab = Tab.SETTINGS
                                !radio.running -> {
                                    sendWhenRunning = true
                                    startListening()
                                }
                                else -> sendPosition()
                            }
                        },
                        onMessage = { callsign ->
                            chatToOpen = callsign
                            tab = Tab.CHAT
                        },
                        onClear = { viewModel.clearPositions() },
                        modifier = modifier,
                        followed = followed,
                        onFollow = { followed = it },
                    )
                    Tab.HISTORY -> HistoryScreen(
                        items = history,
                        actions = historyActions,
                        modifier = modifier,
                        scheduled = scheduled,
                        resent = resent,
                        running = radio.running,
                        now = now,
                        known = known,
                    )
                    Tab.SETTINGS -> SettingsScreen(
                        settings = settings,
                        onChange = viewModel::updateSettings,
                        onBeforeRevokeMicrophone = viewModel::stopListening,
                        groupKeyFingerprint = groupKey?.fingerprint,
                        keyBusy = keyBusy,
                        onSetPassphrase = viewModel::setGroupPassphrase,
                        onClearKey = { viewModel.clearGroupKey() },
                        modifier = modifier,
                        radio = SettingsRadioStatus(
                            running = radio.running,
                            route = radio.route,
                            restartPending = restartPending,
                            pttDevice = pttDevice,
                        ),
                        actions = SettingsActions(onRestartLink = viewModel::restartLink, onTestTone = { viewModel.testTone() }, onAutoSpeed = viewModel::onAutoSpeed),
                    )
                }
                // Above the keyboard it would cover the text being typed, so it goes to the top then.
                SnackbarHost(snackbar, Modifier.align(if (WindowInsets.isImeVisible) Alignment.TopCenter else Alignment.BottomCenter))
            }
        }
        // Not cleared when the id is missing: after a process restart the history is empty for a moment.
        history.firstOrNull { it.id == openImage }?.let { ImageViewer(it, onDismiss = { openImage = null }) }
    }
}

/** "Larger text" setting: scales fonts by 1.3 on top of the system font size. */
@Composable
private fun LargeText(on: Boolean, content: @Composable () -> Unit) {
    if (!on) return content()
    val d = LocalDensity.current
    CompositionLocalProvider(LocalDensity provides Density(d.density, d.fontScale * 1.3f), content = content)
}
