package com.radiome.feature.transceiver.ui

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.Resources
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.drawable.BitmapDrawable
import android.location.Location
import android.view.MotionEvent
import android.view.ViewConfiguration
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.filled.Info
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import com.radiome.feature.transceiver.settings.Health
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.radiome.data.StationPosition
import com.radiome.feature.transceiver.Presenters
import com.radiome.feature.transceiver.i18n.tr
import com.radiome.feature.transceiver.map.AreaDownloader
import com.radiome.feature.transceiver.map.MapGeo
import com.radiome.feature.transceiver.map.MapLocation
import com.radiome.feature.transceiver.map.MapGeo.latLon
import com.radiome.feature.transceiver.map.OfflineMaps
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import org.osmdroid.config.Configuration
import org.osmdroid.events.MapEventsReceiver
import org.osmdroid.tileprovider.MapTileProviderBasic
import org.osmdroid.tileprovider.tilesource.TileSourceFactory
import org.osmdroid.util.BoundingBox
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.CopyrightOverlay
import org.osmdroid.views.overlay.Overlay
import org.osmdroid.views.overlay.MapEventsOverlay
import org.osmdroid.views.overlay.Marker
import org.osmdroid.views.overlay.Polyline
import org.osmdroid.views.overlay.ScaleBarOverlay
import org.osmdroid.views.overlay.mylocation.GpsMyLocationProvider
import org.osmdroid.views.overlay.mylocation.IMyLocationProvider
import org.osmdroid.views.overlay.mylocation.MyLocationNewOverlay
import java.io.File
import kotlin.math.ceil
import kotlin.math.hypot
import kotlin.math.max

/**
 * Stations on an OpenStreetMap map. Every position shown here arrived sealed with the group key and was opened on
 * this phone. Markers carry the callsign and fade as fixes age, trails show where each station went in the last few
 * hours, and tapping one gives distance and bearing from you. Tiles are cached on disk as you browse, imported map
 * files cover areas never viewed online, and tile downloads can be turned off altogether.
 */
@Composable
fun MapScreen(
    positions: List<StationPosition>,
    trails: Map<String, List<MapGeo.LatLon>>,
    hasKey: Boolean,
    fingerprint: String?,
    now: Long,
    send: SendPositionUi = SendPositionUi(),
    onSendPosition: () -> Unit,
    onMessage: (callsign: String) -> Unit,
    onClear: () -> Unit,
    modifier: Modifier = Modifier,
    /** [MapGeo.key] of the station the map keeps centred on; the caller only stores what [onFollow] gives it. */
    followed: String? = null,
    onFollow: (String?) -> Unit = {},
) {
    val context = LocalContext.current
    remember { configureOsmdroid(context) }
    var map by remember { mutableStateOf<MapView?>(null) }
    val layers = remember { StationLayers() }
    var centered by remember { mutableStateOf(MapCamera.saved) }
    var selected by rememberSaveable { mutableStateOf(followed) }
    var showTrails by remember { mutableStateOf(OfflineMaps.showTrails(context)) }
    var onlineTiles by remember { mutableStateOf(OfflineMaps.onlineTiles(context)) }
    var showOfflineDialog by remember { mutableStateOf(false) }
    var confirmClear by remember { mutableStateOf(false) }
    var locationAllowed by remember { mutableStateOf(MapLocation.granted(context)) }
    var preciseLocation by remember { mutableStateOf(MapLocation.precise(context)) }
    var locationServicesOn by remember { mutableStateOf(MapLocation.servicesOn(context)) }
    // The user may change any of these in Android's settings and come back.
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        locationAllowed = MapLocation.granted(context)
        preciseLocation = MapLocation.precise(context)
        locationServicesOn = MapLocation.servicesOn(context)
    }
    val scope = rememberCoroutineScope()
    var saving by remember { mutableStateOf<AreaDownloader.Progress?>(null) }
    var saveJob by remember { mutableStateOf<Job?>(null) }
    var saveResult by remember { mutableStateOf<String?>(null) }
    var liveFix by remember { mutableStateOf<MapGeo.LatLon?>(null) }
    var myLocation by remember { mutableStateOf<LiveLocationOverlay?>(null) }
    var followRequested by remember { mutableStateOf(false) }

    val me: MapGeo.LatLon? = liveFix ?: positions.firstOrNull { it.own }?.latLon()
    val selectedStation = positions.firstOrNull { MapGeo.key(it) == selected }
    val onSelect: (String?) -> Unit = { selected = it }
    val followedStation = positions.firstOrNull { MapGeo.key(it) == followed }
    // Picking or centring another station ends following, or the next fix would pull the map away again.
    val lookAt: (StationPosition) -> Unit = { if (MapGeo.key(it) != followed) onFollow(null) }

    val locationLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { granted ->
        locationAllowed = MapLocation.granted(context)
        preciseLocation = MapLocation.precise(context)
        locationServicesOn = MapLocation.servicesOn(context)
        // "Allow" and "Use precise" can be tapped while a station is followed; only one of the two may move the map.
        if (granted.values.any { it } && followed == null) followRequested = true
    }
    val askLocation: () -> Unit = {
        PermissionPrompts.markAsked(context, MapLocation.PERMISSIONS.toList())
        locationLauncher.launch(MapLocation.PERMISSIONS)
    }
    val centerOnMe = {
        onFollow(null)
        when {
            !locationAllowed -> askLocation()
            !locationServicesOn -> MapLocation.openLocationSettings(context)
            else -> { followRequested = true }
        }
    }
    val saveArea: () -> Unit = save@{
        if (saveJob?.isActive == true) return@save
        val view = map ?: return@save
        val box = view.boundingBox
        val plan = MapGeo.planSave(box.latNorth, box.latSouth, box.lonEast, box.lonWest, view.zoomLevelDouble) ?: return@save
        saveResult = null
        // Busy from the first tap, not from the first finished tile, so a second tap can't start another save.
        saving = AreaDownloader.Progress(0, plan.sumOf { it.count }, 0, 0)
        saveJob = scope.launch {
            try {
                val done = AreaDownloader.save(plan) { p -> view.post { saving = p } }
                saveResult = if (done.failed == 0) {
                    tr("Area saved: %d new tiles. It now works offline.", done.saved)
                } else {
                    tr("Saved %d tiles, %d failed. Check the internet connection and save again.", done.saved, done.failed)
                }
            } finally {
                saving = null
                saveJob = null
                view.tileProvider.clearTileCache()
                view.invalidate()
            }
        }
    }

    val openLocationSettings: () -> Unit = { MapLocation.openLocationSettings(context) }
    BoxWithConstraints(modifier.fillMaxSize()) {
        // A square map: full width on a phone held upright, never taller than about half the screen, so the info
        // above and the positions below always have room. The map draws only inside its square.
        val mapSide = minOf(maxWidth, maxHeight * 0.55f)
        Column(Modifier.fillMaxSize()) {
            MapInfoPanel(
                hasKey = hasKey,
                fingerprint = fingerprint,
                radioOn = send.radioOn,
                gps = when {
                    !locationAllowed -> tr("Location not allowed")
                    !locationServicesOn -> tr("Location off")
                    liveFix == null -> tr("Finding you…")
                    !preciseLocation -> tr("Approximate location")
                    else -> tr("GPS live")
                },
                onlineTiles = onlineTiles,
                stations = positions.count { !it.own },
                locationProblem = when {
                    !locationAllowed -> Triple(tr("Allow location to see yourself on the map."), tr("Allow"), askLocation)
                    !locationServicesOn -> Triple(tr("Location is off on this phone, so the map can't find you."), tr("Turn on"), openLocationSettings)
                    !preciseLocation -> Triple(tr("Approximate location only: you can show up to 3 km off."), tr("Use precise"), askLocation)
                    else -> null
                },
                saving = saving,
                onCancelSave = { saveJob?.cancel() },
            )

            Box(
                Modifier
                    .align(Alignment.CenterHorizontally)
                    .size(mapSide)
                    .clipToBounds()
                    .testTag("map"),
            ) {
                AndroidView(
                    factory = { ctx ->
                        MapView(ctx).apply {
                            // Compose can detach and re-attach the view (tab changes, layout passes); by default osmdroid
                            // tears the map down on detach, leaving overlays unusable. We detach it ourselves in onRelease.
                            setDestroyMode(false)
                            setTileSource(TileSourceFactory.MAPNIK)
                            setUseDataConnection(onlineTiles)
                            setMultiTouchControls(true)
                            endFollowOnDrag(this) { onFollow(null) }
                            isTilesScaledToDpi = true
                            MapCamera.restore(this)
                            overlays.add(MapEventsOverlay(object : MapEventsReceiver {
                                override fun singleTapConfirmedHelper(p: GeoPoint?): Boolean {
                                    onSelect(null)
                                    return false
                                }

                                override fun longPressHelper(p: GeoPoint?): Boolean = false
                            }))
                            val margin = (8 * resources.displayMetrics.density).toInt()
                            overlays.add(ScaleBarOverlay(this).apply { setScaleBarOffset(margin, margin) })
                            overlays.add(CopyrightOverlay(ctx))
                            map = this
                        }
                    },
                    onRelease = { view ->
                        // The only place the map is torn down: Compose is done with this view for good.
                        MapCamera.save(view)
                        if (map === view) map = null
                        view.onDetach()
                    },
                    update = { view ->
                        // With a live fix the GPS dot is "you"; the last position you sent would be a second, older you.
                        val shown = if (liveFix != null) positions.filterNot { it.own } else positions
                        val drawn = if (showTrails) trails else trails.filterKeys { it == followed }
                        layers.render(view, shown, drawn, now, selected, followed, onSelect)
                    },
                    modifier = Modifier.fillMaxSize(),
                )
            }

            Row(
                Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                SendPositionButton(
                    hasKey = hasKey,
                    send = send,
                    lastSent = positions.firstOrNull { it.own }?.let { MapGeo.ageMs(it, now) },
                    onClick = onSendPosition,
                    modifier = Modifier.weight(1f),
                )
                MapIconButton(MapIcons.myLocation, tr("My location"), active = myLocation?.isFollowLocationEnabled == true) { centerOnMe() }
                MapIconButton(MapIcons.showAll, tr("Show all"), enabled = positions.isNotEmpty()) {
                    onFollow(null)
                    myLocation?.disableFollowLocation()
                    map?.let { fit(it, positions) }
                }
                MapIconButton(MapIcons.trails, tr("Trails"), active = showTrails) {
                    showTrails = !showTrails
                    OfflineMaps.setShowTrails(context, showTrails)
                }
                MapIconButton(MapIcons.layers, tr("Offline maps"), active = !onlineTiles) { showOfflineDialog = true }
            }
            HorizontalDivider()

            Box(Modifier.fillMaxWidth().weight(1f)) {
                if (selectedStation != null) {
                    StationDetails(
                        p = selectedStation,
                        me = me,
                        now = now,
                        following = followedStation === selectedStation,
                        onFollow = {
                            if (MapGeo.key(selectedStation) == followed) {
                                onFollow(null)
                            } else {
                                followRequested = false
                                myLocation?.disableFollowLocation()
                                onFollow(MapGeo.key(selectedStation))
                            }
                        },
                        onCenter = {
                            lookAt(selectedStation)
                            myLocation?.disableFollowLocation()
                            map?.controller?.animateTo(GeoPoint(selectedStation.position.latitude, selectedStation.position.longitude), 16.0, 600L)
                        },
                        onMessage = { onMessage(selectedStation.callsign) },
                        onClose = { selected = null },
                    )
                } else {
                    StationList(
                        positions = MapGeo.sortForList(positions, me),
                        me = me,
                        now = now,
                        followed = followed,
                        onPick = { p ->
                            lookAt(p)
                            selected = MapGeo.key(p)
                            myLocation?.disableFollowLocation()
                            map?.controller?.animateTo(GeoPoint(p.position.latitude, p.position.longitude), 15.0, 600L)
                        },
                        onClear = { confirmClear = true },
                    )
                }
            }
        }
    }

    if (showOfflineDialog) {
        OfflineMapsDialog(
            onlineTiles = onlineTiles,
            onOnlineChange = {
                onlineTiles = it
                OfflineMaps.setOnlineTiles(context, it)
                // "Off" means no internet at all, including a save in progress.
                if (!it) saveJob?.cancel()
                map?.setUseDataConnection(it)
            },
            onFilesChanged = { map?.let { reloadTiles(it, onlineTiles) } },
            savePlan = remember(showOfflineDialog) {
                map?.let { MapGeo.planSave(it.boundingBox.latNorth, it.boundingBox.latSouth, it.boundingBox.lonEast, it.boundingBox.lonWest, it.zoomLevelDouble) }
            },
            saving = saving,
            saveResult = saveResult,
            onSave = saveArea,
            onCancelSave = { saveJob?.cancel() },
            onDismiss = { showOfflineDialog = false },
        )
    }

    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            title = { Text(tr("Clear positions?")) },
            text = { Text(tr("Removes every station and trail from this phone. New positions will appear as they arrive.")) },
            confirmButton = {
                TextButton(onClick = {
                    confirmClear = false
                    selected = null
                    onFollow(null)
                    onClear()
                }) { Text(tr("Clear positions")) }
            },
            dismissButton = { TextButton(onClick = { confirmClear = false }) { Text(tr("Cancel")) } },
        )
    }

    // First positions: frame them once; after that the user moves the map.
    LaunchedEffect(positions.isNotEmpty(), map) {
        val m = map
        if (!centered && m != null && positions.isNotEmpty()) {
            m.post { fit(m, positions) }
            centered = true
        }
    }

    // Each new fix of the followed station moves the map there, keeping the zoom. Not before the first framing of all
    // stations, and posted so that it runs after it.
    LaunchedEffect(map, followed, followedStation?.position, centered) {
        val m = map ?: return@LaunchedEffect
        val fix = followedStation?.position ?: return@LaunchedEffect
        if (centered) m.post { m.controller.animateTo(GeoPoint(fix.latitude, fix.longitude)) }
    }

    // A station that was cleared or forgotten can't stay selected. An empty list is not proof: after a process restart
    // the positions are still loading, and the restored selection has to survive that.
    LaunchedEffect(selectedStation == null, positions.isEmpty()) {
        if (selectedStation == null && positions.isNotEmpty()) selected = null
    }

    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle, map) {
        // Only pause and resume here. This effect can restart while the view is still on screen (a new lifecycle
        // owner, a new view), so tearing the map down here crashed the next render; AndroidView's onRelease does it.
        val view = map
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> view?.onResume()
                Lifecycle.Event.ON_PAUSE -> view?.onPause()
                else -> Unit
            }
        }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            view?.let { MapCamera.save(it) }
        }
    }

    // Live GPS dot, only while the map is on screen and in the foreground. LocationManager based: works offline.
    DisposableEffect(lifecycle, map, locationAllowed) {
        val view = map
        if (view == null || !locationAllowed) {
            onDispose { }
        } else {
            val overlay = LiveLocationOverlay(view) { fix -> view.post { liveFix = fix } }
            view.overlays.add(overlay)
            myLocation = overlay
            val observer = LifecycleEventObserver { _, event ->
                when (event) {
                    Lifecycle.Event.ON_RESUME -> overlay.enableMyLocation()
                    Lifecycle.Event.ON_PAUSE -> overlay.disableMyLocation()
                    else -> Unit
                }
            }
            lifecycle.addObserver(observer)
            if (lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) overlay.enableMyLocation()
            onDispose {
                lifecycle.removeObserver(observer)
                overlay.disableMyLocation()
                view.overlays.remove(overlay)
                if (myLocation === overlay) myLocation = null
            }
        }
    }

    LaunchedEffect(followRequested, myLocation) {
        val overlay = myLocation ?: return@LaunchedEffect
        val view = map ?: return@LaunchedEffect
        if (!followRequested) return@LaunchedEffect
        followRequested = false
        if (view.zoomLevelDouble < 14.0) view.controller.setZoom(16.0)
        overlay.enableFollowLocation()
        // No live fix yet: show the last position we sent while the GPS warms up.
        if (overlay.myLocation == null) {
            positions.firstOrNull { it.own }?.let { view.controller.animateTo(GeoPoint(it.position.latitude, it.position.longitude)) }
        }
    }
}

/** What "Send my position" needs to know to say what a tap will do. */
data class SendPositionUi(
    val radioOn: Boolean = true,
    /** Waiting for the radio to start or for a GPS fix, or going out. */
    val sending: Boolean = false,
    /** Automatic sending interval from Settings; 0 is off. */
    val autoEveryMin: Int = 0,
)

/**
 * The top of the map screen: one line of status (encryption key, GPS, radio, maps, stations), the one problem that
 * needs a tap, map save progress, and a help section behind the info button.
 */
@Composable
private fun MapInfoPanel(
    hasKey: Boolean,
    fingerprint: String?,
    radioOn: Boolean,
    gps: String,
    onlineTiles: Boolean,
    stations: Int,
    locationProblem: Triple<String, String, () -> Unit>?,
    saving: AreaDownloader.Progress?,
    onCancelSave: () -> Unit,
) {
    var help by rememberSaveable { mutableStateOf(!hasKey) }
    Surface(
        Modifier.fillMaxWidth(),
        color = if (hasKey) MaterialTheme.colorScheme.surfaceContainer else MaterialTheme.colorScheme.errorContainer,
    ) {
        Column(Modifier.padding(start = 12.dp, end = 4.dp, top = 2.dp, bottom = 4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconBadge(
                    Icons.Filled.Lock,
                    container = healthColor(if (hasKey) Health.OK else Health.PROBLEM).copy(alpha = 0.18f),
                    content = healthColor(if (hasKey) Health.OK else Health.PROBLEM),
                    size = 28.dp,
                )
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        if (hasKey) tr("Encrypted · key %s", fingerprint) else tr("No group key: positions can't be sent or read"),
                        style = MaterialTheme.typography.labelLarge,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        listOf(
                            gps,
                            if (radioOn) tr("Radio on") else tr("Radio off"),
                            if (onlineTiles) tr("Maps online") else tr("Saved maps only"),
                            tr("Stations: %d", stations),
                        ).joinToString(" · "),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                    )
                }
                IconButton(onClick = { help = !help }) {
                    Icon(Icons.Filled.Info, contentDescription = if (help) tr("Hide help") else tr("Map help"))
                }
            }
            locationProblem?.let { (text, button, action) ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Filled.Warning, contentDescription = null, tint = RadioColors.repaired, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(text, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                    TextButton(onClick = action) { Text(button) }
                }
            }
            saving?.let { p ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(tr("Saving map %d/%d", p.done, p.total), style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                    TextButton(onClick = onCancelSave) { Text(tr("Cancel")) }
                }
            }
            if (help) {
                Column(Modifier.padding(end = 8.dp, bottom = 4.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    listOf(
                        tr("Blue is you. Green: a fix from the last 15 minutes, amber: older, grey: older than an hour."),
                        tr("Tap a station for its distance and bearing from you, and Message to chat with it."),
                        tr("Buttons under the map: follow me, show every station, trails of the last 6 hours, offline maps."),
                        tr("Encrypted traffic is not allowed on amateur radio bands. Use licence-free (PMR446, FRS) or licensed private channels."),
                    ).forEach { Text(it, style = MaterialTheme.typography.bodySmall) }
                }
            }
        }
    }
}

/** The main action, saying what a tap does now: set a key first, turn the radio on and send, or just send. */
@Composable
private fun SendPositionButton(hasKey: Boolean, send: SendPositionUi, lastSent: Long?, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val (title, detail) = when {
        !hasKey -> tr("Set group key") to tr("Positions are only sent encrypted")
        send.sending -> tr("Sending position…") to tr("Waiting for the radio and a GPS fix")
        !send.radioOn -> tr("Turn radio on and send") to tr("The radio is off")
        else -> tr("Send my position") to listOfNotNull(
            lastSent?.let { tr("Sent %s", Presenters.formatAge(it)) } ?: tr("Not sent yet"),
            send.autoEveryMin.takeIf { it > 0 }?.let { tr("auto every %d min", it) },
        ).joinToString(" · ")
    }
    Button(
        onClick = onClick,
        enabled = !send.sending,
        modifier = modifier.heightIn(min = 48.dp),
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
    ) {
        if (send.sending) {
            CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
        } else {
            Icon(if (hasKey) Icons.Filled.LocationOn else Icons.Filled.Lock, contentDescription = null, modifier = Modifier.size(20.dp))
        }
        Spacer(Modifier.width(8.dp))
        Column(Modifier.weight(1f, fill = false)) {
            Text(title, style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(detail, style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun MapIconButton(icon: ImageVector, label: String, active: Boolean = false, enabled: Boolean = true, onClick: () -> Unit) {
    val m = Modifier.size(44.dp)
    if (active) {
        FilledIconButton(onClick = onClick, enabled = enabled, modifier = m) { Icon(icon, contentDescription = label) }
    } else {
        FilledTonalIconButton(onClick = onClick, enabled = enabled, modifier = m) { Icon(icon, contentDescription = label) }
    }
}

/** Material symbols the core icon set lacks, drawn from their 24 dp path data. */
private object MapIcons {
    private fun icon(name: String, path: String) = ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f)
        .addPath(addPathNodes(path), fill = SolidColor(Color.Black))
        .build()

    val myLocation = icon(
        "MyLocation",
        "M12,8c-2.21,0 -4,1.79 -4,4s1.79,4 4,4 4,-1.79 4,-4 -1.79,-4 -4,-4zM20.94,11c-0.46,-4.17 -3.77,-7.48 -7.94,-7.94L13,1h-2v2.06" +
            "C6.83,3.52 3.52,6.83 3.06,11L1,11v2h2.06c0.46,4.17 3.77,7.48 7.94,7.94L11,23h2v-2.06c4.17,-0.46 7.48,-3.77 7.94,-7.94L23,13v-2" +
            "h-2.06zM12,19c-3.87,0 -7,-3.13 -7,-7s3.13,-7 7,-7 7,3.13 7,7 -3.13,7 -7,7z",
    )
    val showAll = icon(
        "ShowAll",
        "M15,3l2.3,2.3 -2.89,2.87 1.42,1.42L18.7,6.7 21,9L21,3zM3,9l2.3,-2.3 2.87,2.89 1.42,-1.42L6.7,5.3 9,3L3,3zM9,21l-2.3,-2.3 " +
            "2.89,-2.87 -1.42,-1.42L5.3,17.3 3,15v6zM21,15l-2.3,2.3 -2.87,-2.89 -1.42,1.42 2.89,2.87L15,21h6z",
    )
    val trails = icon(
        "Trails",
        "M23,8c0,1.1 -0.9,2 -2,2 -0.18,0 -0.35,-0.02 -0.51,-0.07l-3.56,3.55c0.05,0.16 0.07,0.34 0.07,0.52 0,1.1 -0.9,2 -2,2s-2,-0.9 " +
            "-2,-2c0,-0.18 0.02,-0.36 0.07,-0.52l-2.55,-2.55c-0.16,0.05 -0.34,0.07 -0.52,0.07s-0.36,-0.02 -0.52,-0.07l-4.55,4.56" +
            "c0.05,0.16 0.07,0.33 0.07,0.51 0,1.1 -0.9,2 -2,2s-2,-0.9 -2,-2 0.9,-2 2,-2c0.18,0 0.35,0.02 0.51,0.07l4.56,-4.55" +
            "C8.02,9.36 8,9.18 8,9c0,-1.1 0.9,-2 2,-2s2,0.9 2,2c0,0.18 -0.02,0.36 -0.07,0.52l2.55,2.55c0.16,-0.05 0.34,-0.07 0.52,-0.07" +
            "s0.36,0.02 0.52,0.07l3.55,-3.56C19.02,8.35 19,8.18 19,8c0,-1.1 0.9,-2 2,-2s2,0.9 2,2z",
    )
    val layers = icon(
        "Layers",
        "M11.99,18.54l-7.37,-5.73L3,14.07l9,7 9,-7 -1.63,-1.27 -7.38,5.74zM12,16l7.36,-5.73L21,9l-9,-7 -9,7 1.63,1.27L12,16z",
    )
}

@Composable
private fun FreshnessDot(p: StationPosition, now: Long) {
    val color = Color(stationColor(p, now))
    val description = when {
        p.own -> tr("You")
        else -> when (MapGeo.freshness(MapGeo.ageMs(p, now))) {
            MapGeo.Freshness.FRESH -> tr("Recent")
            MapGeo.Freshness.AGING -> tr("Getting old")
            MapGeo.Freshness.STALE -> tr("Old position")
        }
    }
    Box(Modifier.size(12.dp).background(color, CircleShape).semantics { contentDescription = description })
}

@Composable
private fun StationList(
    positions: List<StationPosition>,
    me: MapGeo.LatLon?,
    now: Long,
    followed: String?,
    onPick: (StationPosition) -> Unit,
    onClear: () -> Unit,
) {
    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(vertical = 4.dp),
    ) {
        if (positions.isEmpty()) {
            item {
                Text(
                    tr("No positions yet. Ask the group to send theirs."),
                    Modifier.padding(12.dp),
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
        itemsIndexed(positions, key = { _, it -> MapGeo.key(it) }) { i, p ->
            if (i > 0) RowDivider()
            Row(
                Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable { onPick(p) }.padding(horizontal = 16.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                FreshnessDot(p, now)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(label(p), style = MaterialTheme.typography.titleSmall)
                    Text(
                        listOfNotNull(
                            Presenters.formatAge(MapGeo.ageMs(p, now)),
                            if (p.own) null else MapGeo.formatRange(me, p.latLon()),
                            p.position.speedMps?.takeIf { it >= 0.5 }?.let { MapGeo.formatSpeed(it) },
                            if (MapGeo.key(p) == followed) tr("Following") else null,
                        ).joinToString(" · "),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        if (positions.isNotEmpty()) {
            item {
                TextButton(onClick = onClear, modifier = Modifier.padding(horizontal = 4.dp)) {
                    Icon(Icons.Filled.Delete, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(tr("Clear positions"))
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun StationDetails(
    p: StationPosition,
    me: MapGeo.LatLon?,
    now: Long,
    following: Boolean,
    onFollow: () -> Unit,
    onCenter: () -> Unit,
    onMessage: () -> Unit,
    onClose: () -> Unit,
) {
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            FreshnessDot(p, now)
            Spacer(Modifier.width(10.dp))
            Text(label(p), style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
            IconButton(onClick = onClose) { Icon(Icons.Filled.Close, contentDescription = tr("Close")) }
        }
        Text(Presenters.formatCoordinates(p.position.latitude, p.position.longitude), style = MaterialTheme.typography.bodyMedium)
        if (!p.own) {
            Text(
                MapGeo.formatRange(me, p.latLon())?.let { tr("From you: %s", it) } ?: tr("Send your position or tap My location to see distance and bearing."),
                style = MaterialTheme.typography.bodyMedium,
            )
        }
        Text(
            listOfNotNull(
                tr("Fix %s", Presenters.formatAge(MapGeo.ageMs(p, now))),
                p.position.accuracyM?.let { "±$it m" },
                p.snrDb?.let { "SNR %.0f dB".format(java.util.Locale.ROOT, it) },
            ).joinToString(" · "),
            style = MaterialTheme.typography.bodySmall,
        )
        val motion = listOfNotNull(
            p.position.speedMps?.let { MapGeo.formatSpeed(it) },
            p.position.courseDeg?.takeIf { (p.position.speedMps ?: 0.0) >= 0.5 }?.let { "%s %d°".format(java.util.Locale.ROOT, MapGeo.compassPoint(it), it.toInt()) },
            p.position.altitudeM?.let { tr("altitude %d m", it) },
        )
        if (motion.isNotEmpty()) Text(motion.joinToString(" · "), style = MaterialTheme.typography.bodySmall)
        if (following) {
            val age = MapGeo.ageMs(p, now)
            Text(tr("Following · last fix %s", Presenters.formatAge(age)), style = MaterialTheme.typography.labelLarge)
            if (age >= MapGeo.FRESH_MS) {
                Text(
                    tr("No new position for a while. Positions arrive only when the other phone sends them. Automatic sending is turned on there, in Settings."),
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (!p.own && p.callsign.isNotBlank()) {
                Button(onClick = onMessage) {
                    Icon(Icons.AutoMirrored.Filled.Send, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(tr("Message"))
                }
            }
            OutlinedButton(onClick = onCenter) { Text(tr("Center")) }
            if (!p.own) CheckChip(following, tr("Follow"), onFollow)
        }
    }
}

@Composable
private fun OfflineMapsDialog(
    onlineTiles: Boolean,
    onOnlineChange: (Boolean) -> Unit,
    onFilesChanged: () -> Unit,
    savePlan: List<MapGeo.TileRange>?,
    saving: AreaDownloader.Progress?,
    saveResult: String?,
    onSave: () -> Unit,
    onCancelSave: () -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var revision by remember { mutableIntStateOf(0) }
    val files = remember(revision) { OfflineMaps.list(context) }
    var status by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            busy = true
            status = tr("Importing…")
            scope.launch {
                status = when (val r = OfflineMaps.import(context, uri)) {
                    is OfflineMaps.ImportResult.Imported -> tr("Imported %s", r.name)
                    OfflineMaps.ImportResult.NotAMapFile -> tr("Not a map file. Use .mbtiles, .gemf, .sqlite or .zip.")
                    is OfflineMaps.ImportResult.Failed -> tr("Import failed: %s", r.reason)
                }
                busy = false
                revision++
                onFilesChanged()
            }
        }
    }

    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text(tr("Offline maps")) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    tr("Areas you have viewed stay available offline for 30 days. For places you haven't viewed yet, import a map file (MBTiles, GEMF, osmdroid SQLite or ZIP) made on a computer."),
                    style = MaterialTheme.typography.bodySmall,
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(tr("Download map tiles"), style = MaterialTheme.typography.bodyMedium)
                        Text(
                            tr("Off: no internet use, and the tile server can't see which area you look at."),
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    Switch(checked = onlineTiles, onCheckedChange = onOnlineChange)
                }
                HorizontalDivider()
                Text(tr("Save the area on screen"), style = MaterialTheme.typography.bodyMedium)
                Text(
                    when {
                        !onlineTiles -> tr("Turn on map downloads to save an area.")
                        savePlan == null -> tr("This area is too big to save at once. Zoom in, then save it in parts.")
                        else -> tr(
                            "About %d tiles, zoom %d to %d. OpenStreetMap allows up to 250 tiles per save: zoom in for street detail, out for a wider area.",
                            savePlan.sumOf { it.count }, savePlan.first().z, savePlan.last().z,
                        )
                    },
                    style = MaterialTheme.typography.bodySmall,
                )
                if (saving != null) {
                    Text(tr("Saving %d of %d…", saving.done, saving.total), style = MaterialTheme.typography.bodySmall)
                    LinearProgressIndicator(
                        progress = { if (saving.total == 0) 0f else saving.done.toFloat() / saving.total },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    TextButton(onClick = onCancelSave) { Text(tr("Cancel")) }
                } else {
                    FilledTonalButton(onClick = onSave, enabled = onlineTiles && savePlan != null) { Text(tr("Save this area")) }
                }
                saveResult?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                HorizontalDivider()
                if (files.isEmpty()) {
                    Text(tr("No map files imported."), style = MaterialTheme.typography.bodySmall)
                }
                files.forEach { f ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(f.name, style = MaterialTheme.typography.bodyMedium)
                            Text(formatSize(f), style = MaterialTheme.typography.bodySmall)
                        }
                        IconButton(enabled = !busy, onClick = {
                            OfflineMaps.delete(f)
                            revision++
                            onFilesChanged()
                        }) { Icon(Icons.Filled.Delete, contentDescription = tr("Delete %s", f.name)) }
                    }
                }
                status?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss, enabled = !busy) { Text(tr("Done")) } },
        dismissButton = {
            TextButton(onClick = { picker.launch(arrayOf("*/*")) }, enabled = !busy) { Text(tr("Import map file")) }
        },
    )
}

private fun formatSize(f: File): String {
    val mb = f.length() / (1024.0 * 1024.0)
    return if (mb >= 1) "%.1f MB".format(java.util.Locale.ROOT, mb) else "%d KB".format(java.util.Locale.ROOT, f.length() / 1024)
}

private fun label(p: StationPosition): String = when {
    p.own -> tr("You") + p.callsign.takeIf { it.isNotEmpty() }?.let { " ($it)" }.orEmpty()
    else -> p.callsign
}

private const val COLOR_OWN = 0xFF1E88E5.toInt()
private const val COLOR_FRESH = 0xFF2E7D32.toInt()
private const val COLOR_AGING = 0xFFEF8F00.toInt()
private const val COLOR_STALE = 0xFF9E9E9E.toInt()

private fun stationColor(p: StationPosition, now: Long): Int = when {
    p.own -> COLOR_OWN
    else -> when (MapGeo.freshness(MapGeo.ageMs(p, now))) {
        MapGeo.Freshness.FRESH -> COLOR_FRESH
        MapGeo.Freshness.AGING -> COLOR_AGING
        MapGeo.Freshness.STALE -> COLOR_STALE
    }
}

/**
 * The stations' trails and markers, in two folders so the map's other overlays keep their place. Rebuilt only when
 * something visible changes: the ticking clock alone redraws nothing until a fix crosses a freshness step.
 */
private class StationLayers {
    /** Our trail and marker overlays currently on the map, kept directly in its overlay list. */
    private val shown = ArrayList<Overlay>()
    private var lastSignature: Any? = null
    private val icons = HashMap<String, StationIcon>()

    fun render(
        view: MapView,
        positions: List<StationPosition>,
        trailPoints: Map<String, List<MapGeo.LatLon>>,
        now: Long,
        selected: String?,
        followed: String?,
        onSelect: (String?) -> Unit,
    ) {
        val colors = positions.map { stationColor(it, now) }
        val signature = listOf(positions, trailPoints, colors, selected, followed)
        if (signature == lastSignature) return
        lastSignature = signature

        view.overlays.removeAll(shown.toSet())
        shown.clear()
        val trails = ArrayList<Overlay>()
        val markers = ArrayList<Overlay>()
        val density = view.resources.displayMetrics.density
        val colorByKey = positions.zip(colors).associate { (p, c) -> MapGeo.key(p) to c }
        // The followed station's trail is drawn last, opaque and wider than the others.
        for ((key, points) in trailPoints.entries.sortedBy { it.key == followed }) {
            val color = colorByKey[key] ?: COLOR_STALE
            trails.add(Polyline(view).apply {
                setPoints(points.map { GeoPoint(it.latitude, it.longitude) })
                val stands = key == followed
                outlinePaint.color = (color and 0x00FFFFFF) or ((if (stands) 0xFF else 0xA0) shl 24)
                outlinePaint.strokeWidth = (if (stands) 7 else 4) * density
                outlinePaint.strokeCap = Paint.Cap.ROUND
                outlinePaint.strokeJoin = Paint.Join.ROUND
                // Let taps on a trail fall through to the map, which clears the selection.
                setOnClickListener { _, _, _ -> false }
            })
        }
        // The selected station is drawn last, on top of the others.
        for ((p, color) in positions.zip(colors).sortedBy { MapGeo.key(it.first) == selected }) {
            val key = MapGeo.key(p)
            val isSelected = key == selected
            val text = label(p)
            val icon = icons.getOrPut("$text|$color|$isSelected") { stationIcon(view.resources, text, color, isSelected) }
            markers.add(Marker(view).apply {
                position = GeoPoint(p.position.latitude, p.position.longitude)
                this.icon = icon.drawable
                setAnchor(Marker.ANCHOR_CENTER, icon.anchorV)
                title = text
                setOnMarkerClickListener { _, _ ->
                    onSelect(key)
                    true
                }
            })
        }
        // Just above the tap catcher, so the scale bar, copyright and GPS dot stay on top.
        val at = view.overlays.indexOfFirst { it is MapEventsOverlay } + 1
        view.overlays.addAll(at, trails + markers)
        shown += trails
        shown += markers
        if (icons.size > 200) icons.clear()
        view.invalidate()
    }
}

/** A map that knows when osmdroid has torn it down, so nothing is added to it afterwards. */
private class StationIcon(val drawable: BitmapDrawable, val anchorV: Float)

/** A coloured dot with the callsign in a small label under it, so stations are told apart without tapping. */
private fun stationIcon(res: Resources, label: String, color: Int, selected: Boolean): StationIcon {
    val d = res.displayMetrics.density
    val radius = (if (selected) 11f else 8f) * d
    val stroke = (if (selected) 3.5f else 2.5f) * d
    val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = 12f * d * res.configuration.fontScale
        this.color = 0xFF202020.toInt()
        isFakeBoldText = selected
    }
    val pad = 4f * d
    val gap = 2f * d
    val textWidth = if (label.isEmpty()) 0f else text.measureText(label)
    val pillHeight = if (label.isEmpty()) 0f else text.descent() - text.ascent() + 2 * pad
    val dot = 2 * (radius + stroke)
    val width = ceil(max(dot, textWidth + 2 * pad)).toInt()
    val height = ceil(dot + (if (label.isEmpty()) 0f else gap + pillHeight)).toInt()
    val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bitmap)
    val cx = width / 2f
    val cy = radius + stroke
    val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color }
    val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = stroke
        this.color = if (selected) 0xFF000000.toInt() else 0xFFFFFFFF.toInt()
    }
    canvas.drawCircle(cx, cy, radius, fill)
    canvas.drawCircle(cx, cy, radius, ring)
    if (label.isNotEmpty()) {
        val top = dot + gap
        val rect = RectF(cx - textWidth / 2 - pad, top, cx + textWidth / 2 + pad, top + pillHeight)
        val pill = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = 0xE6FFFFFF.toInt() }
        canvas.drawRoundRect(rect, pillHeight / 2, pillHeight / 2, pill)
        val border = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = d
            this.color = color
        }
        canvas.drawRoundRect(rect, pillHeight / 2, pillHeight / 2, border)
        canvas.drawText(label, cx - textWidth / 2, top + pad - text.ascent(), text)
    }
    return StationIcon(BitmapDrawable(res, bitmap), cy / height)
}

/**
 * Calls [onDrag] when one finger drags [view] past the touch slop. A touch listener sees touches before osmdroid does;
 * map scroll events cannot be used, because our own animateTo raises them too. A gesture that ever had a second finger
 * is a pinch: when one finger lifts first, the other still sends one-finger moves.
 */
@SuppressLint("ClickableViewAccessibility") // Only watches: every touch still reaches the map.
private fun endFollowOnDrag(view: MapView, onDrag: () -> Unit) {
    val slop = ViewConfiguration.get(view.context).scaledTouchSlop
    var x = 0f
    var y = 0f
    var pinch = false
    view.setOnTouchListener { _, e ->
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                x = e.x
                y = e.y
                pinch = false
            }
            MotionEvent.ACTION_POINTER_DOWN -> pinch = true
            MotionEvent.ACTION_MOVE -> if (!pinch && hypot(e.x - x, e.y - y) > slop) onDrag()
        }
        false
    }
}

/** osmdroid's "my location" dot that also reports each fix, for distance and bearing to the other stations. */
private class LiveLocationOverlay(view: MapView, private val onFix: (MapGeo.LatLon) -> Unit) :
    MyLocationNewOverlay(
        GpsMyLocationProvider(view.context).apply {
            setLocationUpdateMinTime(2_000L)
            setLocationUpdateMinDistance(3f)
        },
        view,
    ) {
    override fun onLocationChanged(location: Location?, source: IMyLocationProvider?) {
        super.onLocationChanged(location, source)
        location?.let { onFix(MapGeo.LatLon(it.latitude, it.longitude)) }
    }
}

/** Where the map was looking, kept while the app runs so switching tabs doesn't throw the view back to the world. */
private object MapCamera {
    private var center: GeoPoint? = null
    private var zoom: Double = 3.0
    val saved: Boolean get() = center != null

    fun save(view: MapView) {
        center = GeoPoint(view.mapCenter.latitude, view.mapCenter.longitude)
        zoom = view.zoomLevelDouble
    }

    fun restore(view: MapView) {
        view.controller.setZoom(zoom)
        center?.let { view.controller.setCenter(it) }
    }
}

private fun fit(view: MapView, positions: List<StationPosition>) {
    if (positions.isEmpty()) return
    if (positions.size == 1) {
        view.controller.setZoom(15.0)
        view.controller.setCenter(GeoPoint(positions[0].position.latitude, positions[0].position.longitude))
        return
    }
    val points = positions.map { GeoPoint(it.position.latitude, it.position.longitude) }
    val box = BoundingBox.fromGeoPoints(points)
    // Stations at (nearly) the same spot make a zero-size box, which would zoom in to the maximum.
    if (box.latitudeSpan < 1e-4 && box.longitudeSpanWithDateLine < 1e-4) {
        view.controller.setZoom(17.0)
        view.controller.setCenter(box.centerWithDateLine)
        return
    }
    view.zoomToBoundingBox(box.increaseByScale(1.4f), true, 64)
}

/** A new tile provider rescans the map folder, so imported or deleted map files take effect right away. */
private fun reloadTiles(view: MapView, online: Boolean) {
    view.setTileProvider(MapTileProviderBasic(view.context.applicationContext, TileSourceFactory.MAPNIK))
    view.setUseDataConnection(online)
    view.invalidate()
}

/**
 * osmdroid setup: identify the app to the OSM tile servers (their usage policy requires a real user agent) and keep
 * a large tile cache in app storage, with tiles treated as fresh for 30 days so viewed areas work offline. Imported
 * map files sit in the base folder, where osmdroid looks for archives.
 */
private fun configureOsmdroid(context: Context) {
    val cfg = Configuration.getInstance()
    cfg.load(context, context.getSharedPreferences("osmdroid", Context.MODE_PRIVATE))
    cfg.userAgentValue = context.packageName
    val base = OfflineMaps.folder(context)
    cfg.osmdroidBasePath = base
    cfg.osmdroidTileCache = File(base, "tiles")
    cfg.tileFileSystemCacheMaxBytes = 600L * 1024 * 1024
    cfg.tileFileSystemCacheTrimBytes = 500L * 1024 * 1024
    cfg.expirationExtendedDuration = 30L * 24 * 60 * 60 * 1000
}
