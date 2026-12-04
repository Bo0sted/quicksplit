package com.quicksplit.editor

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Matrix
import android.graphics.RectF
import android.net.Uri
import android.provider.MediaStore
import android.provider.Settings
import android.view.TextureView
import android.widget.Toast
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.Player

private enum class Panel { CANVAS, ROTATE }

@Composable
fun EditorScreen(vm: EditorViewModel, onOpenVideo: () -> Unit) {
    val source = vm.source
    Column(Modifier.fillMaxSize().background(Color.Black).safeDrawingPadding()) {
        if (source == null) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                when {
                    vm.openedUri != null && vm.loadError == null -> CircularProgressIndicator()
                    else -> Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        vm.loadError?.let { Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(16.dp)) }
                        Button(onOpenVideo) { Text("Open video") }
                    }
                }
            }
            return@Column
        }

        var panel by remember { mutableStateOf<Panel?>(null) }
        var showExport by remember { mutableStateOf(false) }

        VideoPreview(vm.player, source, vm.canvas, vm.rotation, Modifier.weight(1f).fillMaxWidth())

        Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(vm::togglePlay) {
                Icon(
                    painterResource(if (vm.playing) R.drawable.ic_pause else R.drawable.ic_play),
                    if (vm.playing) "Pause" else "Play",
                )
            }
            Text(
                "${formatTime(vm.playheadUs)} / ${formatTime(vm.totalUs)}",
                fontFamily = FontFamily.Monospace,
                fontSize = 13.sp,
                color = Color(0xFFCCCCCC),
            )
        }

        Timeline(
            clips = vm.clips,
            playheadUs = vm.playheadUs,
            selected = vm.selected,
            thumbnails = vm.thumbnails,
            aspect = source.aspect,
            onScrubStart = vm::startScrub,
            onScrub = vm::seekTo,
            onScrubEnd = vm::endScrub,
            onSelect = vm::select,
        )

        when (panel) {
            Panel.CANVAS -> Options(CanvasRatio.entries, vm.canvas, { it.label }) { vm.canvas = it }
            Panel.ROTATE -> Options(listOf(0, 90, 180, 270), vm.rotation, { "$it°" }) { vm.rotation = it }
            null -> {}
        }

        Row(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
            Tool(R.drawable.ic_canvas, "Canvas", active = panel == Panel.CANVAS) {
                panel = if (panel == Panel.CANVAS) null else Panel.CANVAS
            }
            Tool(R.drawable.ic_rotate, "Rotate", active = panel == Panel.ROTATE) {
                panel = if (panel == Panel.ROTATE) null else Panel.ROTATE
            }
            Tool(R.drawable.ic_split, "Split", enabled = vm.canSplit, onClick = vm::split)
            Tool(R.drawable.ic_delete, "Delete", enabled = vm.canDelete, onClick = vm::deleteSelected)
            Tool(R.drawable.ic_delete_left, "Del left", enabled = vm.canDeleteLeft, onClick = vm::deleteLeft)
            Tool(R.drawable.ic_delete_right, "Del right", enabled = vm.canDeleteRight, onClick = vm::deleteRight)
            Tool(R.drawable.ic_export, "Export") { showExport = true }
        }

        if (showExport) {
            ExportDialog(source, vm.canvas, onDismiss = { showExport = false }) { quality, frameRate ->
                showExport = false
                vm.export(quality, frameRate)
            }
        }
        when (val state = vm.exportState) {
            is ExportState.Running -> ProgressDialog(state.progress, vm::cancelExport)
            is ExportState.Done -> DoneDialog(source.uri, vm::dismissExport)
            is ExportState.Failed -> AlertDialog(
                onDismissRequest = vm::dismissExport,
                confirmButton = { TextButton(vm::dismissExport) { Text("OK") } },
                title = { Text("Export failed") },
                text = { Text(state.message) },
            )
            ExportState.Idle -> {}
        }
    }
}

@Composable
private fun VideoPreview(player: Player, source: SourceInfo, canvas: CanvasRatio, rotation: Int, modifier: Modifier) {
    BoxWithConstraints(modifier.background(Color(0xFF101010)), contentAlignment = Alignment.Center) {
        val videoAspect = if (rotation % 180 != 0) 1 / source.aspect else source.aspect
        val canvasSize = fit(canvas.ratio ?: videoAspect, maxWidth, maxHeight)
        Box(Modifier.size(canvasSize).background(Color.Black), contentAlignment = Alignment.Center) {
            val videoSize = fit(videoAspect, canvasSize.width, canvasSize.height)
            val (w, h) = with(LocalDensity.current) { videoSize.width.toPx() to videoSize.height.toPx() }
            AndroidView(
                factory = { TextureView(it).also(player::setVideoTextureView) },
                update = { it.setTransform(rotationMatrix(rotation, w, h)) },
                onRelease = player::clearVideoTextureView,
                modifier = Modifier.size(videoSize),
            )
        }
    }
}

private fun fit(aspect: Float, maxWidth: Dp, maxHeight: Dp) =
    if (maxWidth / maxHeight > aspect) DpSize(maxHeight * aspect, maxHeight) else DpSize(maxWidth, maxWidth / aspect)

/** Turns the texture about its center and rescales it so the turned frame fills the view, as PlayerView does. */
private fun rotationMatrix(degrees: Int, width: Float, height: Float) = Matrix().apply {
    if (degrees == 0) return@apply
    postRotate(degrees.toFloat(), width / 2, height / 2)
    val turned = RectF(0f, 0f, width, height).also(::mapRect)
    postScale(width / turned.width(), height / turned.height(), width / 2, height / 2)
}

@Composable
private fun <T> Options(options: List<T>, current: T, label: (T) -> String, onPick: (T) -> Unit) {
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        options.forEach { FilterChip(selected = it == current, onClick = { onPick(it) }, label = { Text(label(it)) }) }
    }
}

@Composable
private fun RowScope.Tool(icon: Int, label: String, enabled: Boolean = true, active: Boolean = false, onClick: () -> Unit) {
    val color = when {
        !enabled -> Color.White.copy(alpha = 0.3f)
        active -> MaterialTheme.colorScheme.primary
        else -> Color.White
    }
    Column(
        Modifier.weight(1f).clickable(enabled = enabled, onClick = onClick).padding(vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(painterResource(icon), null, tint = color)
        Text(label, color = color, fontSize = 11.sp, maxLines = 1)
    }
}

@Composable
private fun ExportDialog(source: SourceInfo, canvas: CanvasRatio, onDismiss: () -> Unit, onExport: (Quality, Int?) -> Unit) {
    val qualities = Quality.entries.filter {
        when (it) {
            Quality.LOSSLESS -> canvas == CanvasRatio.ORIGINAL
            Quality.FULL -> true
            else -> it.shortSide!! < source.shortSide
        }
    }
    val frameRates = listOf(null, 30, 24).filter { it == null || it < source.frameRate - 1 }
    var quality by remember { mutableStateOf(qualities.first()) }
    var frameRate by remember { mutableStateOf<Int?>(null) }

    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = {
            TextButton({ onExport(quality, frameRate.takeIf { quality != Quality.LOSSLESS }) }) { Text("Export") }
        },
        dismissButton = { TextButton(onDismiss) { Text("Cancel") } },
        title = { Text("Export") },
        text = {
            Column {
                qualities.forEach { q ->
                    Row(
                        Modifier.fillMaxWidth().selectable(q == quality) { quality = q }.padding(vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(q == quality, null)
                        Column(Modifier.padding(start = 8.dp)) {
                            Text(q.label)
                            val detail = when (q) {
                                Quality.LOSSLESS -> "Fastest, no quality loss"
                                Quality.FULL -> "${source.shortSide}p, re-encoded"
                                else -> "Re-encoded"
                            }
                            Text(detail, style = MaterialTheme.typography.bodySmall, color = Color.Gray)
                        }
                    }
                }
                if (canvas != CanvasRatio.ORIGINAL) {
                    Text(
                        "Lossless needs the canvas set to Original",
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(top = 4.dp),
                    )
                }
                if (quality != Quality.LOSSLESS && frameRates.size > 1) {
                    Text("Frame rate", Modifier.padding(top = 12.dp, bottom = 4.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        frameRates.forEach { fps ->
                            FilterChip(fps == frameRate, { frameRate = fps }, label = { Text(fps?.let { "$it fps" } ?: "Original") })
                        }
                    }
                }
            }
        },
    )
}

@Composable
private fun ProgressDialog(progress: Float, onCancel: () -> Unit) {
    AlertDialog(
        onDismissRequest = {},
        confirmButton = { TextButton(onCancel) { Text("Cancel") } },
        title = { Text("Exporting ${(progress * 100).toInt()}%") },
        text = { LinearProgressIndicator(progress = { progress }, Modifier.fillMaxWidth()) },
    )
}

@Composable
private fun DoneDialog(original: Uri, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val activity = LocalActivity.current
    var message by remember { mutableStateOf<String?>(null) }
    val notFound = "Couldn't find the original in your gallery"

    val trash = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) {
        if (it.resultCode == Activity.RESULT_OK) {
            Toast.makeText(context, "Original moved to trash", Toast.LENGTH_SHORT).show()
            activity?.finish()
        }
    }
    fun trashMedia(media: Uri) {
        val request = MediaStore.createTrashRequest(context.contentResolver, listOf(media), true)
        trash.launch(IntentSenderRequest.Builder(request.intentSender).build())
    }
    // Looking the original up by name needs read access to the media library
    val readAccess = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        val media = if (granted) Gallery.mediaStoreUri(context, original) else null
        if (media != null) trashMedia(media) else message = notFound
    }
    val canRead = context.checkSelfPermission(Manifest.permission.READ_MEDIA_VIDEO) == PackageManager.PERMISSION_GRANTED
    val openManageMedia = {
        context.startActivity(Intent(Settings.ACTION_REQUEST_MANAGE_MEDIA, Uri.parse("package:${context.packageName}")))
    }
    val readThenManage = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { openManageMedia() }

    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = { TextButton(onDismiss) { Text("Done") } },
        dismissButton = {
            TextButton({
                val media = Gallery.mediaStoreUri(context, original)
                when {
                    media != null -> trashMedia(media)
                    !canRead -> readAccess.launch(Manifest.permission.READ_MEDIA_VIDEO)
                    else -> message = notFound
                }
            }) { Text("Delete original") }
        },
        title = { Text("Saved to gallery") },
        text = {
            Column {
                Text("Movies/Quicksplit")
                message?.let { Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(top = 8.dp)) }
                // Media management access lets the trash request skip Android's confirmation
                if (!MediaStore.canManageMedia(context)) {
                    TextButton(
                        onClick = { if (canRead) openManageMedia() else readThenManage.launch(Manifest.permission.READ_MEDIA_VIDEO) },
                        modifier = Modifier.padding(top = 8.dp),
                    ) { Text("Skip the delete confirmation next time") }
                }
            }
        },
    )
}
