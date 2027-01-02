package com.radiome.feature.transceiver.ui

import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.WindowCompat
import com.radiome.data.TransferRecord
import com.radiome.feature.transceiver.i18n.tr

private const val MAX_ZOOM = 8f

/** A stored picture on the whole screen: two fingers zoom it, and a zoomed picture can be moved up to its edges. */
@Composable
fun ImageViewer(record: TransferRecord, onDismiss: () -> Unit) {
    val bytes = remember(record.id, record.payload?.size) { record.payload?.let { displayImageBytes(record.contentType, it) } } ?: return
    // A dialog, so the screen underneath keeps its place and Back reaches the viewer first.
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        // The dialog has its own window: without this its bar icons stay white on a light surface.
        val view = LocalView.current
        val light = MaterialTheme.colorScheme.surface.luminance() > 0.5f
        SideEffect {
            val window = (view.parent as? DialogWindowProvider)?.window ?: return@SideEffect
            WindowCompat.getInsetsController(window, view).apply {
                isAppearanceLightStatusBars = light
                isAppearanceLightNavigationBars = light
            }
        }
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
            var scale by remember { mutableFloatStateOf(1f) }
            var offset by remember { mutableStateOf(Offset.Zero) }
            var screen by remember { mutableStateOf(IntSize.Zero) }
            var picture by remember { mutableStateOf(IntSize.Zero) }
            val gestures = rememberTransformableState { zoom, pan, _ ->
                scale = (scale * zoom).coerceIn(1f, MAX_ZOOM)
                val x = maxOf(0f, (picture.width * scale - screen.width) / 2)
                val y = maxOf(0f, (picture.height * scale - screen.height) / 2)
                offset = Offset((offset.x + pan.x).coerceIn(-x, x), (offset.y + pan.y).coerceIn(-y, y))
            }
            Box(Modifier.fillMaxSize().onSizeChanged { screen = it }.transformable(gestures), contentAlignment = Alignment.Center) {
                PayloadImage(
                    bytes, tr("Picture"),
                    Modifier.onSizeChanged { picture = it }.graphicsLayer {
                        scaleX = scale
                        scaleY = scale
                        translationX = offset.x
                        translationY = offset.y
                    },
                    enlarge = true,
                )
            }
            Box(Modifier.fillMaxSize().safeDrawingPadding()) {
                FilledTonalIconButton(onClick = onDismiss, modifier = Modifier.align(Alignment.TopEnd).padding(8.dp)) {
                    Icon(Icons.Filled.Close, contentDescription = tr("Close"))
                }
            }
        }
    }
}
