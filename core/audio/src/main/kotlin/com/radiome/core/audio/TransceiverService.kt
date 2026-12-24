package com.radiome.core.audio

import android.Manifest
import android.app.ActivityManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.os.Binder
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.Log
import com.radiome.core.dsp.modem.MfskModemEngine
import com.radiome.core.dsp.modem.ModemConfig
import com.radiome.core.protocol.arq.ArqConfig
import com.radiome.core.protocol.crypto.GroupKey
import com.radiome.core.protocol.link.InMemorySessionStore
import com.radiome.core.protocol.link.LinkController
import com.radiome.core.protocol.link.LinkEvent
import com.radiome.core.protocol.link.LinkState
import com.radiome.core.protocol.link.SessionStore
import com.radiome.core.protocol.payload.ContentType
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Foreground service that owns the audio engine and the [LinkController], so long transfers keep running with the
 * screen off. The UI binds to it, reads [link], and calls into the link through [onLink]. Declared with the
 * `microphone|mediaPlayback` types.
 *
 * Binding does not start the radio: [start] (ACTION_START) does, and [stop] (ACTION_STOP, also the notification's
 * Stop action) shuts the link down even while the UI stays bound.
 *
 * The app supplies settings and persistence by making its Application implement [DependenciesProvider]. Without one
 * the service falls back to defaults and in-memory sessions.
 *
 * Android 14+: a microphone foreground service may only be started while the app is visible, so start it from the
 * UI (for example when the user enables listening), not from the background.
 */
class TransceiverService : Service() {
    interface Dependencies {
        val sessionStore: SessionStore
        val modemConfig: ModemConfig
        val arqConfig: ArqConfig
        val audioConfig: AudioEngineConfig
        /** Activity to open when the notification is tapped. */
        val launchIntent: Intent?
        val routePreference: RoutePreference get() = RoutePreference.AUTO
        /** Station callsign sent at the start of every burst; blank for none. */
        val callsign: String get() = ""
        /** Groups this station is in (`#NAME`). */
        val groups: Set<String> get() = emptySet()
        /** Raw 32-byte group key for end-to-end encryption, or null for none. */
        val groupKey: ByteArray? get() = null

        /**
         * Runs on the link thread right after the controller is created, before the UI can reach it. Coroutines
         * launched in [scope] run on the link thread and stop with the link.
         */
        fun onLinkStarted(link: LinkController, scope: CoroutineScope) {}

        fun onLinkStopped(link: LinkController) {}
    }

    interface DependenciesProvider {
        fun transceiverDependencies(): Dependencies
    }

    inner class LocalBinder : Binder() {
        val service: TransceiverService get() = this@TransceiverService
    }

    private val binder = LocalBinder()

    /** Single-threaded: the link controller requires confined state. Everything that touches it runs here. */
    private val linkDispatcher = Dispatchers.Default.limitedParallelism(1)
    private val scope = CoroutineScope(SupervisorJob() + linkDispatcher)

    // Main-thread state.
    private var linkScope: CoroutineScope? = null
    @Volatile private var lastStatus = "Listening"
    private var dependencies: Dependencies? = null
    private var engine: AndroidAudioEngine? = null
    private var routeMonitor: AudioRouteMonitor? = null
    private var launchIntent: Intent? = null

    private val _link = MutableStateFlow<LinkController?>(null)
    /** The running link, or null while the radio is off. */
    val link: StateFlow<LinkController?> = _link.asStateFlow()

    private val _route = MutableStateFlow<AudioRoute?>(null)
    val route: StateFlow<AudioRoute?> = _route.asStateFlow()

    private val _errors = MutableSharedFlow<String>(extraBufferCapacity = 4)
    /** Why the radio could not be turned on. */
    val errors: SharedFlow<String> = _errors.asSharedFlow()

    val audioEngine: AndroidAudioEngine? get() = engine

    override fun onBind(intent: Intent?): IBinder = binder

    override fun onCreate() {
        super.onCreate()
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "Radio transceiver", NotificationManager.IMPORTANCE_LOW).apply {
                description = "Shown while RadioMe listens to or transmits over the radio"
            },
        )
        nm.createNotificationChannel(
            NotificationChannel(MESSAGE_CHANNEL_ID, "Received messages", NotificationManager.IMPORTANCE_HIGH).apply {
                description = "Alerts you to messages received while RadioMe is in the background"
            },
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            shutDown()
            return START_NOT_STICKY
        }
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            shutDown()
            return START_NOT_STICKY
        }
        if (!startInForeground(notification("Listening"))) {
            shutDown()
            return START_NOT_STICKY
        }
        startLink()
        // Not sticky: Android 14+ refuses to restart a microphone service from the background.
        return START_NOT_STICKY
    }

    private var serialPtt: UsbSerialPtt? = null
    private val _pttDevice = MutableStateFlow<String?>(null)
    /** USB serial adapter keying PTT, or null (none needed, none found, or access not granted yet). */
    val pttDevice: StateFlow<String?> = _pttDevice.asStateFlow()

    private val _pttMissing = MutableStateFlow(false)
    /**
     * The running link keys PTT over USB serial but no adapter is open: bursts still play, yet the radio is not
     * keyed, so nothing goes on the air unless its VOX happens to be on.
     */
    val pttMissing: StateFlow<Boolean> = _pttMissing.asStateFlow()

    private val usbReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                UsbManager.ACTION_USB_DEVICE_DETACHED -> {
                    // Only our adapter going away closes the keyer; another USB device (the audio side of a cable,
                    // a hub port) leaves it alone. Either way look again, in case a second adapter is attached.
                    val gone = usbDevice(intent)
                    val keyer = serialPtt ?: return
                    if (gone == null || keyer.isUsing(gone)) keyer.close()
                    refreshPtt(askPermission = false)
                }
                UsbManager.ACTION_USB_DEVICE_ATTACHED -> {
                    // A newly plugged adapter: ask again even if access to an earlier one was refused. Wait a moment
                    // first: when the user ticked "always open RadioMe", Android grants access just after this
                    // broadcast, and asking before that would pop a needless dialog.
                    usbAccessDenied = false
                    mainHandler.removeCallbacks(attachRefresh)
                    mainHandler.postDelayed(attachRefresh, ATTACH_SETTLE_MS)
                }
                UsbSerialPtt.ACTION_PERMISSION -> {
                    if (intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)) {
                        refreshPtt()
                    } else {
                        // Refused: stay on the VOX fallback and do not pop the dialog again until the next plug-in.
                        usbAccessDenied = true
                    }
                }
            }
        }
    }
    private val mainHandler = Handler(Looper.getMainLooper())
    private val attachRefresh = Runnable { refreshPtt() }
    private var usbReceiverRegistered = false
    private var usbAccessDenied = false

    /** Look for the PTT adapter again (after plugging it in, or once access was granted). */
    fun refreshPtt(askPermission: Boolean = true) {
        val keyer = serialPtt ?: return
        keyer.refresh(askPermission = askPermission && !usbAccessDenied)
        _pttDevice.value = keyer.deviceName
        _pttMissing.value = !keyer.ready
    }

    private fun usbDevice(intent: Intent): UsbDevice? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        intent.getParcelableExtra(UsbManager.EXTRA_DEVICE, UsbDevice::class.java)
    } else {
        @Suppress("DEPRECATION")
        intent.getParcelableExtra(UsbManager.EXTRA_DEVICE)
    }

    private fun registerUsbReceiver() {
        if (usbReceiverRegistered) return
        val filter = IntentFilter().apply {
            addAction(UsbSerialPtt.ACTION_PERMISSION)
            addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED)
            addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(usbReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("UnspecifiedRegisterReceiverFlag")
            registerReceiver(usbReceiver, filter)
        }
        usbReceiverRegistered = true
    }

    private fun unregisterUsbReceiver() {
        mainHandler.removeCallbacks(attachRefresh)
        if (!usbReceiverRegistered) return
        runCatching { unregisterReceiver(usbReceiver) }
        usbReceiverRegistered = false
    }

    /** Run [block] on the link thread. Returns null when the radio is off. */
    suspend fun <T> onLink(block: (LinkController) -> T): T? = withContext(linkDispatcher) { _link.value?.let(block) }

    /** Stop and start the link so new modem / ARQ / audio settings take effect. Partial transfers persist. */
    fun restartLink() {
        if (linkScope == null) return
        stopLink()
        startLink()
    }

    /** Turn the radio off and leave the foreground. A bound UI keeps the (idle) service alive. Main thread. */
    fun stopRadio() = shutDown()

    fun setRoutePreference(preference: RoutePreference) {
        routeMonitor?.preference = preference
    }

    fun setOutputGain(gain: Float) {
        engine?.outputGain = gain
    }

    /** New callsign for the running link (the next start reads it from the dependencies). */
    fun setCallsign(callsign: String) {
        scope.launch { _link.value?.callsign = callsign }
    }

    fun setGroups(groups: Set<String>) {
        scope.launch { _link.value?.groups = groups }
    }

    /**
     * Location was just granted while the radio runs: enter the foreground again with the location type, so position
     * beacons keep getting fixes with the screen off. Call from the visible UI (main thread).
     */
    fun refreshForegroundTypes() {
        if (linkScope == null) return
        startInForeground(notification(lastStatus))
    }

    fun setGroupKey(raw: ByteArray?) {
        scope.launch { _link.value?.groupKey = raw?.let(::GroupKey) }
    }

    private fun startLink() {
        if (linkScope != null) return
        val deps = (application as? DependenciesProvider)?.transceiverDependencies() ?: DefaultDependencies
        val ls = CoroutineScope(scope.coroutineContext + SupervisorJob(scope.coroutineContext[Job]))
        val audio = AndroidAudioEngine(this, deps.audioConfig)
        val monitor = AudioRouteMonitor(this)
        monitor.preference = deps.routePreference
        monitor.start()
        audio.preferredInput = monitor.route.value.input
        audio.preferredOutput = monitor.route.value.output
        val opened = runCatching { audio.startCapture() }
        if (opened.isFailure) {
            Log.w(TAG, "could not open the microphone", opened.exceptionOrNull())
            monitor.stop()
            audio.close()
            _errors.tryEmit("Could not open the microphone. Another app may be using it.")
            shutDown()
            return
        }
        when (deps.audioConfig.pttMode) {
            PttMode.SERIAL_RTS, PttMode.SERIAL_DTR -> {
                val keyer = UsbSerialPtt(this, useRts = deps.audioConfig.pttMode == PttMode.SERIAL_RTS)
                audio.ptt = keyer
                serialPtt = keyer
                registerUsbReceiver()
                usbAccessDenied = false // starting the radio is an explicit retry
                refreshPtt()
            }
            else -> Unit
        }
        val controller = LinkController(
            audio, ls, deps.arqConfig, MfskModemEngine(deps.modemConfig), deps.sessionStore, callsign = deps.callsign,
        )
        controller.groups = deps.groups
        controller.groupKey = deps.groupKey?.let(::GroupKey)

        linkScope = ls
        dependencies = deps
        engine = audio
        routeMonitor = monitor
        launchIntent = deps.launchIntent

        ls.launch {
            deps.onLinkStarted(controller, ls)
            controller.start()
        }
        // Set here, not on the link thread, so a stop right after the start cannot be overtaken. onLink() calls
        // queue behind the block above.
        _link.value = controller
        ls.launch {
            controller.events.collect {
                // Position beacons repeat every few minutes, and another group's look like any unreadable message.
                val alert = it is LinkEvent.MessageReceived && it.unreadable == null && it.payload.type != ContentType.POSITION
                if (alert && !isAppVisible()) notifyMessage(it as LinkEvent.MessageReceived)
            }
        }
        // On the main thread like stopLink(), so no status can be posted after the notification was removed.
        ls.launch(Dispatchers.Main) {
            controller.state.collect { s ->
                val text = when (s) {
                    LinkState.LISTENING -> "Listening"
                    LinkState.RECEIVING -> "Receiving"
                    LinkState.TRANSMITTING -> "Transmitting"
                }
                lastStatus = text
                getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, notification(text))
            }
        }
        ls.launch {
            monitor.route.collect {
                audio.preferredInput = it.input
                audio.preferredOutput = it.output
                _route.value = it
            }
        }
    }

    private fun stopLink() {
        val ls = linkScope ?: return
        val controller = _link.value
        _link.value = null
        _route.value = null
        ls.cancel()
        linkScope = null
        routeMonitor?.stop()
        routeMonitor = null
        engine?.close() // also releases the PTT keyer
        engine = null
        serialPtt = null
        _pttDevice.value = null
        _pttMissing.value = false
        unregisterUsbReceiver()
        if (controller != null) dependencies?.onLinkStopped(controller)
        dependencies = null
    }

    private fun shutDown() {
        stopLink()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    /** False with the screen off or another app in front; the foreground service alone does not count as visible. */
    private fun isAppVisible(): Boolean {
        val info = ActivityManager.RunningAppProcessInfo()
        ActivityManager.getMyMemoryState(info)
        return info.importance <= ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND
    }

    private fun notifyMessage(e: LinkEvent.MessageReceived) {
        val text = when (e.payload.type) {
            ContentType.TEXT -> e.payload.asText().take(MESSAGE_PREVIEW_CHARS)
            ContentType.IMAGE_WEBP, ContentType.IMAGE_PROGRESSIVE -> "Image received"
            ContentType.VOICE -> "Voice note received"
            else -> "File received"
        }
        val n = Notification.Builder(this, MESSAGE_CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_notify_chat)
            .setContentTitle((e.from?.let { "Message from $it" } ?: "Radio message") + (e.group?.let { " in $it" } ?: ""))
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setCategory(Notification.CATEGORY_MESSAGE)
            .setAutoCancel(true)
            .setContentIntent(openAppIntent())
            .build()
        // Tagged by session, so each message keeps its own alert.
        getSystemService(NotificationManager::class.java).notify(MESSAGE_TAG, e.sessionId, n)
    }

    private fun openAppIntent(): PendingIntent? = launchIntent?.let {
        PendingIntent.getActivity(this, 0, it, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }

    private fun notification(status: String): Notification {
        val stop = PendingIntent.getService(
            this, 1, Intent(this, TransceiverService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val builder = Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_headset)
            .setContentTitle("RadioMe")
            .setContentText(status)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            // Status and the Stop button on the lock screen too; nothing private is shown.
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .addAction(Notification.Action.Builder(null, "Stop", stop).build())
        openAppIntent()?.let(builder::setContentIntent)
        return builder.build()
    }

    private fun startInForeground(n: Notification): Boolean = try {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            var types = ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE or ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
            // With location granted, position beacons keep working with the screen off.
            if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
                checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
            ) {
                types = types or ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
            }
            startForeground(NOTIFICATION_ID, n, types)
        } else {
            startForeground(NOTIFICATION_ID, n)
        }
        true
    } catch (e: RuntimeException) {
        // ForegroundServiceStartNotAllowedException / SecurityException when started from the background.
        Log.w(TAG, "could not enter the foreground", e)
        false
    }

    override fun onDestroy() {
        stopLink()
        scope.cancel()
        super.onDestroy()
    }

    private object DefaultDependencies : Dependencies {
        override val sessionStore: SessionStore = InMemorySessionStore()
        override val modemConfig = ModemConfig()
        override val arqConfig = ArqConfig()
        override val audioConfig = AudioEngineConfig()
        override val launchIntent: Intent? = null
    }

    companion object {
        private const val TAG = "TransceiverService"
        private const val MESSAGE_TAG = "message"
        private const val MESSAGE_PREVIEW_CHARS = 500
        private const val ATTACH_SETTLE_MS = 600L
        const val CHANNEL_ID = "radiome.transceiver"
        const val MESSAGE_CHANNEL_ID = "radiome.messages"
        const val NOTIFICATION_ID = 0x5A
        const val ACTION_START = "com.radiome.core.audio.START"
        const val ACTION_STOP = "com.radiome.core.audio.STOP"

        /** Call from the visible UI. */
        fun start(context: Context) {
            context.startForegroundService(Intent(context, TransceiverService::class.java).setAction(ACTION_START))
        }

        fun stop(context: Context) {
            context.startService(Intent(context, TransceiverService::class.java).setAction(ACTION_STOP))
        }
    }
}
