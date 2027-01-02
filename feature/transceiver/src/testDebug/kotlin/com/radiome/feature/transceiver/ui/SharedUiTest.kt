package com.radiome.feature.transceiver.ui

import com.radiome.core.protocol.image.ProgressiveImage
import android.graphics.Bitmap
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.radiome.core.protocol.link.Direction
import com.radiome.core.protocol.payload.ContentType
import com.radiome.data.TransferRecord
import com.radiome.data.TransferStatus
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayOutputStream

/** The picture viewer and the callsign suggestions, which several screens share. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xhdpi")
class SharedUiTest {
    @get:Rule
    val compose = createComposeRule()

    private fun png(): ByteArray {
        val out = ByteArrayOutputStream()
        Bitmap.createBitmap(40, 30, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.PNG, 100, out)
        return out.toByteArray()
    }

    private fun picture(bytes: ByteArray) = TransferRecord(
        id = 1, sessionId = 1, direction = Direction.INCOMING, status = TransferStatus.COMPLETE, contentType = ContentType.IMAGE_WEBP,
        name = "a", text = null, payload = bytes, totalChunks = 1, receivedChunks = 1, fecCorrectedBytes = 0,
        lossPercent = 0.0, repairRounds = 0, profile = "STANDARD", createdAt = 0, updatedAt = 0, peer = "K1ABC",
    )

    @Test
    fun viewerShowsThePictureAndCloses() {
        var closed = 0
        compose.setContent { ImageViewer(picture(png())) { closed++ } }
        compose.onNodeWithContentDescription("Picture").assertIsDisplayed()
        compose.onNodeWithContentDescription("Close").performClick()
        compose.waitForIdle()
        assertEquals(1, closed)
    }

    @Test
    fun viewerSurvivesBytesThatAreNoPicture() {
        compose.setContent { ImageViewer(picture(byteArrayOf(1, 2, 3))) {} }
        compose.onNodeWithText("Image could not be decoded").assertIsDisplayed()
        compose.onNodeWithContentDescription("Close").assertIsDisplayed()
    }

    @Test
    fun tappingAHistoryPictureOpensIt() {
        val opened = mutableListOf<Long>()
        val actions = HistoryActions({}, {}, {}, {}, {}, {}, onOpenImage = { opened += it.id })
        compose.setContent { HistoryScreen(listOf(picture(png())), actions) }
        compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasContentDescription("Image a"))
        compose.onNodeWithContentDescription("Image a").performClick()
        compose.waitForIdle()
        assertEquals(listOf(1L), opened)
    }

    /** A wide screen: on a phone-sized one, a dialog with a text field never reports idle under Robolectric. */
    @Test
    @Config(qualifiers = "w800dp-h1280dp-mdpi")
    fun aSuggestionFillsTheScheduleField() {
        var to = ""
        compose.setContent {
            NewScheduleDialog("", {}, { _, address, _, _ -> to = address }, { _, _ -> }, known = listOf("K1ABC", "#TEAM1"))
        }
        compose.onNodeWithText("K1ABC").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("To (callsign)").assertExists()
        // The exact match is not offered again, so the only "K1ABC" left is the field's text.
        compose.onNodeWithText("#TEAM1").assertDoesNotExist()
        compose.onNodeWithText("K1ABC").assertExists()
    }

    @Test
    fun theSuggestionRowKeepsItsHeightAndIsAbsentWithNothingKnown() {
        val typed = mutableStateOf("")
        val known = mutableStateOf(listOf("K1ABC"))
        compose.setContent { CallsignSuggestions(known.value, typed.value, {}, Modifier.testTag("row")) }
        fun height() = compose.onNodeWithTag("row").getBoundsInRoot().let { it.bottom - it.top }
        assertEquals(48.dp, height())
        typed.value = "ZZZ"
        compose.waitForIdle()
        compose.onNodeWithText("K1ABC").assertDoesNotExist()
        assertEquals(48.dp, height())
        known.value = emptyList()
        compose.waitForIdle()
        compose.onNodeWithTag("row").assertDoesNotExist()
    }

    /** R1.4: a progressive picture opens at its sharpest level. The levels differ in shape, so the size tells which. */
    @Test
    fun aProgressivePictureOpensAtItsSharpestLevel() {
        fun level(width: Int, height: Int) = ByteArrayOutputStream().also {
            Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.PNG, 100, it)
        }.toByteArray()
        val packed = ProgressiveImage.pack(listOf(level(10, 10), level(40, 20)))
        compose.setContent { ImageViewer(picture(packed).copy(contentType = ContentType.IMAGE_PROGRESSIVE)) {} }
        val shown = compose.onNodeWithContentDescription("Picture").getBoundsInRoot()
        assertEquals(2f, (shown.right - shown.left).value / (shown.bottom - shown.top).value, 0.05f)
    }
}
