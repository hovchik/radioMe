package com.radiome.feature.transceiver.ui

import com.radiome.feature.transceiver.map.OfflineMaps
import org.osmdroid.views.overlay.Polyline
import org.osmdroid.views.overlay.FolderOverlay
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onAllNodesWithText
import android.Manifest
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.runtime.CompositionLocalProvider
import androidx.core.app.ActivityOptionsCompat
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.radiome.core.protocol.payload.Position
import com.radiome.data.StationPosition
import com.radiome.feature.transceiver.map.MapGeo
import org.junit.Assert.assertNull
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.mylocation.MyLocationNewOverlay
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowLooper
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Renders the map with stations on it, the state right after sending or receiving a position. */
@RunWith(RobolectricTestRunner::class)
// A typical phone held upright (Robolectric defaults to a 320x470 dp screen, too short for the list under the map).
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xxhdpi")
class MapScreenTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val now = 1_800_000_000_000L
    private val nowSec = now / 1000

    private fun own() = StationPosition("ME1", Position(40.1792, 44.4991, 990, 8, 0.0, null, nowSec - 30), now - 30_000, own = true, snrDb = null)
    private fun other() = StationPosition("K1ABC", Position(40.1810, 44.5100, 1000, 12, 3.0, 90.0, nowSec - 120), now - 100_000, own = false, snrDb = 7.5)

    private fun show(
        positions: List<StationPosition>,
        trails: Map<String, List<MapGeo.LatLon>> = emptyMap(),
        hasKey: Boolean = true,
        send: SendPositionUi = SendPositionUi(),
    ) {
        compose.setContent {
            MapScreen(
                positions = positions,
                trails = trails,
                hasKey = hasKey,
                send = send,
                fingerprint = "AB12",
                now = now,
                onSendPosition = {},
                onMessage = {},
                onClear = {},
            )
        }
        compose.waitForIdle()
    }

    @Test
    fun showsOwnPositionAfterSending() {
        show(listOf(own()))
        compose.onNodeWithText("You (ME1)").assertExists()
    }

    @Test
    fun showsAndOpensAReceivedPosition() {
        val trail = mapOf("K1ABC" to listOf(MapGeo.LatLon(40.18, 44.50), MapGeo.LatLon(40.181, 44.51)))
        show(listOf(other(), own()), trail)
        compose.onNodeWithText("K1ABC").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Message").assertExists()
        compose.onNodeWithText("Center").performClick()
        compose.waitForIdle()
    }

    @Test
    fun showsTwoStationsAtTheSameSpot() {
        val same = other().copy(position = own().position.copy(timeSec = nowSec - 10))
        show(listOf(own(), same))
        compose.onNodeWithContentDescription("Show all").performClick()
        compose.waitForIdle()
    }

    @Test
    fun mapIsASquareAboveThePositions() {
        show(listOf(own(), other()))
        val map = compose.onNodeWithTag("map").getBoundsInRoot()
        assertEquals(map.right - map.left, map.bottom - map.top)
        val list = compose.onNodeWithText("K1ABC").getBoundsInRoot()
        assertTrue("the station list starts below the map", list.top >= map.bottom)
    }

    private var followed by mutableStateOf<String?>(null)
    private var shownPositions by mutableStateOf(emptyList<StationPosition>())

    private fun showFollowing(vararg stations: StationPosition) {
        shownPositions = stations.toList()
        compose.setContent {
            MapScreen(
                positions = shownPositions,
                trails = emptyMap(),
                hasKey = true,
                fingerprint = "AB12",
                now = now,
                onSendPosition = {},
                onMessage = {},
                onClear = {},
                followed = followed,
                onFollow = { followed = it },
            )
        }
        compose.waitForIdle()
    }

    private fun tap(text: String) {
        compose.onNodeWithText(text).performScrollTo().performClick()
        compose.waitForIdle()
    }

    private fun follow() {
        compose.onNodeWithText("K1ABC").performClick()
        compose.waitForIdle()
        tap("Follow")
        assertEquals("K1ABC", followed)
    }

    private fun mapView(): MapView {
        fun find(v: View): MapView? = v as? MapView ?: (v as? ViewGroup)?.let { g ->
            (0 until g.childCount).firstNotNullOfOrNull { find(g.getChildAt(it)) }
        }
        return find(compose.activity.window.decorView)!!
    }

    @Test
    fun followIsTurnedOnAndOffByItsChip() {
        showFollowing(own(), other())
        follow()
        compose.onNodeWithText("Following · last fix 2 min ago").assertExists()
        compose.onNodeWithText("No new position", substring = true).assertDoesNotExist()
        tap("Center")
        assertEquals("K1ABC", followed)
        tap("Follow")
        assertNull(followed)
    }

    @Test
    fun oldFixSaysThatTheOtherPhoneSends() {
        val old = other().copy(position = other().position.copy(timeSec = nowSec - 15 * 60))
        showFollowing(old)
        follow()
        compose.onNodeWithText("No new position", substring = true).assertExists()
    }

    @Test
    fun ownPositionCannotBeFollowed() {
        showFollowing(own())
        compose.onNodeWithText("You (ME1)").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Follow").assertDoesNotExist()
    }

    @Test
    fun mapButtonsAndAnotherStationEndFollowing() {
        showFollowing(own(), other(), other().copy(callsign = "K2XYZ"))
        follow()
        compose.onNodeWithContentDescription("Show all").performClick()
        compose.waitForIdle()
        assertNull(followed)

        tap("Follow")
        compose.onNodeWithContentDescription("My location").performClick()
        compose.waitForIdle()
        assertNull(followed)

        tap("Follow")
        compose.onNodeWithContentDescription("Close").performClick()
        compose.waitForIdle()
        assertEquals("K1ABC", followed)
        compose.onNodeWithText("K1ABC").performClick()
        compose.waitForIdle()
        assertEquals("K1ABC", followed)
        compose.onNodeWithContentDescription("Close").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("K2XYZ").performClick()
        compose.waitForIdle()
        assertNull(followed)
    }

    @Test
    fun oneFingerDragEndsFollowingButAPinchAndATremblingTapDoNot() {
        showFollowing(own(), other())
        follow()
        val map = mapView()

        fun event(action: Int, vararg points: Pair<Float, Float>) {
            val props = Array(points.size) { i -> MotionEvent.PointerProperties().apply { id = i } }
            val coords = Array(points.size) { i -> MotionEvent.PointerCoords().apply { x = points[i].first; y = points[i].second } }
            val e = MotionEvent.obtain(0, 0, action, points.size, props, coords, 0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0)
            compose.runOnUiThread { map.dispatchTouchEvent(e) }
        }
        val second = 1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT

        event(MotionEvent.ACTION_DOWN, 100f to 100f)
        event(MotionEvent.ACTION_MOVE, 103f to 102f)
        event(MotionEvent.ACTION_UP, 103f to 102f)
        assertEquals("K1ABC", followed)

        event(MotionEvent.ACTION_DOWN, 100f to 100f)
        event(MotionEvent.ACTION_POINTER_DOWN or second, 100f to 100f, 300f to 300f)
        event(MotionEvent.ACTION_MOVE, 50f to 50f, 350f to 350f)
        event(MotionEvent.ACTION_POINTER_UP or second, 50f to 50f, 350f to 350f)
        event(MotionEvent.ACTION_MOVE, 250f to 250f)
        event(MotionEvent.ACTION_UP, 250f to 250f)
        assertEquals("K1ABC", followed)

        event(MotionEvent.ACTION_DOWN, 100f to 100f)
        event(MotionEvent.ACTION_MOVE, 300f to 100f)
        event(MotionEvent.ACTION_UP, 300f to 100f)
        assertNull(followed)
    }

    @Test
    fun theMapCentreFollowsANewFixAndKeepsTheZoom() {
        showFollowing(own(), other())
        follow()
        val map = mapView()
        compose.runOnUiThread { map.controller.setZoom(12.0) }
        shownPositions = listOf(own(), other().copy(position = other().position.copy(latitude = 40.3, longitude = 44.7, timeSec = nowSec)))
        compose.waitUntil(5_000) {
            compose.mainClock.advanceTimeByFrame()
            ShadowLooper.idleMainLooper(100, TimeUnit.MILLISECONDS)
            abs(map.mapCenter.latitude - 40.3) < 1e-3 && abs(map.mapCenter.longitude - 44.7) < 1e-3
        }
        assertEquals(12.0, map.zoomLevelDouble, 1e-9)
    }

    /** After process death the positions arrive a moment after the screen: the followed station's panel still opens. */
    @Test
    fun theFollowedStationsPanelOpensWhenPositionsArriveLate() {
        followed = "K1ABC"
        showFollowing()
        shownPositions = listOf(own(), other())
        compose.waitForIdle()
        compose.onNodeWithText("Following · last fix 2 min ago").assertExists()
    }

    /** Only one of "follow me" and "follow station" is on at a time, also when "Use precise" is answered meanwhile. */
    @Test
    fun allowingPreciseLocationKeepsFollowingTheStationOnly() {
        val app = shadowOf(compose.activity.application)
        app.grantPermissions(Manifest.permission.ACCESS_COARSE_LOCATION)
        val granting = object : ActivityResultRegistryOwner {
            override val activityResultRegistry = object : ActivityResultRegistry() {
                override fun <I, O> onLaunch(requestCode: Int, contract: ActivityResultContract<I, O>, input: I, options: ActivityOptionsCompat?) {
                    app.grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION)
                    dispatchResult(requestCode, mapOf(Manifest.permission.ACCESS_FINE_LOCATION to true))
                }
            }
        }
        compose.setContent {
            CompositionLocalProvider(LocalActivityResultRegistryOwner provides granting) {
                MapScreen(
                    positions = listOf(own(), other()), trails = emptyMap(), hasKey = true, fingerprint = "AB12",
                    now = now, onSendPosition = {}, onMessage = {}, onClear = {}, followed = followed, onFollow = { followed = it },
                )
            }
        }
        compose.waitForIdle()
        fun followsMe() = mapView().overlays.filterIsInstance<MyLocationNewOverlay>().single().isFollowLocationEnabled
        follow()
        compose.onNodeWithText("Use precise").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Use precise").assertDoesNotExist()
        assertEquals("K1ABC", followed)
        assertEquals(false, followsMe())

        compose.onNodeWithContentDescription("My location").performClick()
        compose.waitForIdle()
        assertNull(followed)
        assertEquals(true, followsMe())
    }

    @Test
    fun sendButtonSaysWhatATapDoes() {
        show(listOf(own()), send = SendPositionUi(radioOn = false))
        compose.onNodeWithText("Turn radio on and send").assertExists()
    }

    @Test
    fun sendButtonAsksForAKeyFirst() {
        show(emptyList(), hasKey = false)
        compose.onNodeWithText("Set group key").assertExists()
    }

    @Test
    fun sendButtonShowsProgress() {
        show(listOf(own()), send = SendPositionUi(sending = true))
        compose.onNodeWithText("Sending position…").assertExists()
    }

    @Test
    fun clearingPositionsEndsFollowing() {
        showFollowing(own(), other())
        follow()
        compose.onNodeWithContentDescription("Close").performClick()
        compose.waitForIdle()
        tap("Clear positions")
        // The confirmation's button has the same text as the one that opened it.
        compose.onAllNodesWithText("Clear positions").onLast().performClick()
        compose.waitForIdle()
        assertNull(followed)
    }

    /** R5.3: with Trails off, only the followed station's trail is drawn, opaque and wider than an ordinary one. */
    @Test
    fun theFollowedTrailIsShownWithTrailsOffAndStandsOut() {
        fun trail(lat: Double) = listOf(MapGeo.LatLon(lat, 44.50), MapGeo.LatLon(lat, 44.51))
        val trails = mapOf("K1ABC" to trail(40.18), "K2XYZ" to trail(40.19))
        OfflineMaps.setShowTrails(compose.activity, false)
        compose.setContent {
            MapScreen(
                positions = listOf(other(), other().copy(callsign = "K2XYZ")), trails = trails, hasKey = true, fingerprint = "AB12",
                now = now, onSendPosition = {}, onMessage = {}, onClear = {}, followed = followed, onFollow = { followed = it },
            )
        }
        compose.waitForIdle()
        fun lines() = mapView().overlays.flatMap { if (it is FolderOverlay) it.items else listOf(it) }.filterIsInstance<Polyline>()
        assertEquals(0, lines().size)
        followed = "K1ABC"
        compose.waitForIdle()
        val line = lines().single()
        assertEquals(40.18, line.actualPoints.first().latitude, 1e-6)
        assertEquals(0xFF, line.outlinePaint.color ushr 24)
        assertEquals(7 * compose.activity.resources.displayMetrics.density, line.outlinePaint.strokeWidth, 0.1f)
        OfflineMaps.setShowTrails(compose.activity, true)
    }
}
