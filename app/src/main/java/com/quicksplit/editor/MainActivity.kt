package com.quicksplit.editor

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia
import androidx.activity.viewModels
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.dynamicDarkColorScheme

class MainActivity : ComponentActivity() {
    private val vm: EditorViewModel by viewModels()
    private val pickVideo = registerForActivityResult(PickVisualMedia()) { uri -> uri?.let(vm::open) }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        // Videos from Open with, Edit or Share go straight into the editor
        if (vm.openedUri == null) intent.videoUri()?.let(vm::open)
        setContent {
            MaterialTheme(colorScheme = dynamicDarkColorScheme(this)) {
                EditorScreen(vm) { pickVideo.launch(PickVisualMediaRequest(PickVisualMedia.VideoOnly)) }
            }
        }
    }

    override fun onStop() {
        super.onStop()
        vm.player.pause()
    }
}

private fun Intent.videoUri(): Uri? =
    if (action == Intent.ACTION_SEND) getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java) else data
