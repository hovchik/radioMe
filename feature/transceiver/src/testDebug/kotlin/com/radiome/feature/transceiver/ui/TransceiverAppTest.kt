package com.radiome.feature.transceiver.ui

import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.hasScrollToIndexAction
import org.robolectric.shadows.ShadowDialog
import androidx.activity.ComponentDialog
import com.radiome.core.protocol.link.LinkEvent
import android.graphics.Bitmap
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.radiome.core.protocol.link.Direction
import com.radiome.core.protocol.payload.ContentType
import com.radiome.core.protocol.payload.Position
import com.radiome.data.StationPosition
import com.radiome.data.TransferRecord
import com.radiome.data.TransferStatus
import com.radiome.feature.transceiver.FakeClient
import com.radiome.feature.transceiver.FakeCodec
import com.radiome.feature.transceiver.FakeHistory
import com.radiome.feature.transceiver.FakeKeys
import com.radiome.feature.transceiver.FakeLocation
import com.radiome.feature.transceiver.FakePositions
import com.radiome.feature.transceiver.FakeVoice
import com.radiome.feature.transceiver.MemoryPreferences
import com.radiome.feature.transceiver.TransceiverViewModel
import com.radiome.feature.transceiver.link.InMemoryScheduleStore
import com.radiome.feature.transceiver.link.PositionBeacon
import com.radiome.feature.transceiver.link.ScheduledSender
import com.radiome.feature.transceiver.settings.SettingsRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayOutputStream

/** The whole app with a real view model over the fakes: what only the wiring between the screens can break. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xhdpi")
class TransceiverAppTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val history = FakeHistory()
    private val positions = FakePositions()

    private val client = FakeClient()

    private fun show(): TransceiverViewModel {
        val keys = FakeKeys()
        val settings = SettingsRepository(MemoryPreferences(), scope)
        val beacon = PositionBeacon(client, settings, keys, FakeLocation(), scope)
        val scheduler = ScheduledSender(client, settings, keys, beacon, InMemoryScheduleStore(), scope)
        val vm = TransceiverViewModel(client, history, settings, FakeCodec(), positions, keys, beacon, FakeVoice(), scheduler)
        compose.setContent { RadioMeTheme(dynamicColor = false) { TransceiverApp(viewModel = vm) } }
        // A phone reports its insets as soon as the window attaches; until then Compose takes the keyboard for visible.
        keyboard(0)
        return vm
    }

    @After
    fun tearDown() = scope.cancel()

    private fun tap(text: String) {
        compose.onNodeWithText(text).performClick()
        compose.waitForIdle()
    }

    private fun openAllStations() {
        tap("Chat")
        tap("All stations")
    }

    private fun keyboard(heightDp: Int) {
        compose.runOnUiThread {
            val height = (heightDp * compose.activity.resources.displayMetrics.density).toInt()
            val insets = WindowInsetsCompat.Builder()
                .setInsets(WindowInsetsCompat.Type.ime(), Insets.of(0, 0, 0, height))
                .setVisible(WindowInsetsCompat.Type.ime(), height > 0)
                .build()
            // Straight to the Compose view, which listens for them: nothing above it in a test window consumes insets.
            val content = compose.activity.findViewById<ViewGroup>(android.R.id.content)
            ViewCompat.dispatchApplyWindowInsets((content.getChildAt(0) as ViewGroup).getChildAt(0), insets)
        }
        compose.waitForIdle()
    }

    private fun screenBottom() = compose.onRoot().getBoundsInRoot().bottom

    @Test
    fun theMessageBarSitsOnTheKeyboardAndTheNoticeMovesToTheTop() {
        val vm = show()
        openAllStations()
        val field = compose.onNode(hasSetTextAction())
        vm.notify("notice")
        compose.waitUntil(5_000) { compose.onAllNodes(hasText("notice")).fetchSemanticsNodes().isNotEmpty() }
        val closed = field.getBoundsInRoot().bottom
        // Without a keyboard the bar is on the tab bar (80 dp plus the bar's own 8 dp) and the notice above it.
        assertTrue("on the tab bar: $closed of ${screenBottom()}", screenBottom() - closed in 80.dp..100.dp)
        assertTrue(compose.onNodeWithText("notice").getBoundsInRoot().top > screenBottom() / 2)

        keyboard(300)
        val gap = screenBottom() - 300.dp - field.getBoundsInRoot().bottom
        assertTrue("on the keyboard, no band: $gap", gap in 0.dp..12.dp)
        assertTrue(compose.onNodeWithText("notice").getBoundsInRoot().top < 100.dp)
    }

    @Test
    fun followingSurvivesATabSwitch() {
        positions.items.value = listOf(
            StationPosition("K1ABC", Position(40.18, 44.51, 1000, 12, 0.0, null, System.currentTimeMillis() / 1000), System.currentTimeMillis(), false, null),
        )
        show()
        tap("Map")
        tap("K1ABC")
        compose.onNodeWithText("Follow").performScrollTo().performClick()
        compose.waitForIdle()
        tap("Chat")
        tap("Map")
        compose.onNodeWithText("Following · last fix", substring = true).assertExists()
    }

    @Test
    fun closingThePictureReturnsToTheSameConversation() {
        val out = ByteArrayOutputStream()
        Bitmap.createBitmap(40, 30, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.PNG, 100, out)
        history.items.value = listOf(
            TransferRecord(
                1, 1, Direction.OUTGOING, TransferStatus.DELIVERED, ContentType.IMAGE_WEBP, "a", null, out.toByteArray(), 1, 1, 0, 0.0, 0,
                "STANDARD", 0, 0,
            ),
        )
        show()
        openAllStations()
        compose.onNode(hasContentDescription("Picture"), useUnmergedTree = true).performClick()
        compose.waitForIdle()
        compose.onNodeWithContentDescription("Close").performClick()
        compose.waitForIdle()
        compose.onNodeWithContentDescription("Close").assertDoesNotExist()
        compose.onNodeWithText("Everyone on this frequency").assertIsDisplayed()
    }

    private fun hear(callsign: String) {
        client.events.tryEmit(LinkEvent.StationHeard(1, callsign, 10.0))
        compose.waitUntil(5_000) { compose.onAllNodes(hasText(callsign)).fetchSemanticsNodes().isNotEmpty() }
    }

    /** R4.1, real link event to view model to field. */
    @Test
    fun aHeardStationIsSuggestedAndATapFillsTheRadioField() {
        val vm = show()
        hear("EK2B")
        compose.onNodeWithText("EK2B").performScrollTo().performClick()
        compose.waitForIdle()
        assertEquals("EK2B", vm.compose.value.to)
    }

    /** R1.1 and R1.3: a History picture opens, and Android's Back returns to History. */
    @Test
    fun backClosesAPictureOpenedFromHistory() {
        history.items.value = listOf(picture())
        show()
        tap("History")
        compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasContentDescription("Image a"))
        compose.onNodeWithContentDescription("Image a").performClick()
        compose.waitForIdle()
        compose.onNodeWithContentDescription("Close").assertIsDisplayed()
        compose.runOnUiThread { (ShadowDialog.getLatestDialog() as ComponentDialog).onBackPressedDispatcher.onBackPressed() }
        compose.waitForIdle()
        compose.onNodeWithContentDescription("Close").assertDoesNotExist()
        compose.onNodeWithContentDescription("Image a").assertIsDisplayed()
    }

    @Test
    fun deletingTheOpenPictureClosesTheViewer() {
        history.items.value = listOf(picture())
        show()
        openAllStations()
        compose.onNode(hasContentDescription("Picture"), useUnmergedTree = true).performClick()
        compose.waitForIdle()
        history.items.value = emptyList()
        compose.waitUntil(5_000) { compose.onAllNodes(hasContentDescription("Close")).fetchSemanticsNodes().isEmpty() }
    }

    /** R3.2: the focused field ends up above the keyboard on the screens where it starts lower down. */
    @Test
    fun aFocusedSettingsFieldIsAboveTheKeyboard() {
        show()
        tap("Settings")
        compose.onNodeWithText("New quick message").performScrollTo()
        compose.onNodeWithText("New quick message").performClick()
        compose.waitForIdle()
        keyboard(300)
        val bottom = compose.onNodeWithText("New quick message").getBoundsInRoot().bottom
        assertTrue("$bottom of ${screenBottom()}", bottom <= screenBottom() - 300.dp)
    }

    private fun picture() = TransferRecord(
        1, 1, Direction.OUTGOING, TransferStatus.DELIVERED, ContentType.IMAGE_WEBP, "a", null,
        ByteArrayOutputStream().also { Bitmap.createBitmap(40, 30, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray(),
        1, 1, 0, 0.0, 0, "STANDARD", 0, 0,
    )
}
