package com.vintagecam.app

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.view.KeyEvent
import android.view.OrientationEventListener
import android.view.Surface
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import com.vintagecam.app.camera.LutStore
import com.vintagecam.app.camera.VintageCamera
import com.vintagecam.app.settings.SettingsStore
import com.vintagecam.app.ui.Accent
import com.vintagecam.app.ui.Body
import com.vintagecam.app.ui.CameraScreen
import com.vintagecam.app.ui.OnAccent
import com.vintagecam.app.ui.PermissionScreen
import com.vintagecam.app.ui.Silver
import com.vintagecam.app.ui.Surface as UiSurface
import com.vintagecam.filter.Presets
import com.vintagecam.app.ui.DeviceTurn
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow

class MainActivity : ComponentActivity() {

    private val camera by lazy { VintageCamera(applicationContext) }
    private val settings by lazy { SettingsStore(applicationContext) }
    private val luts by lazy { LutStore(applicationContext) }

    /** Volume keys act as a shutter button, like a real camera. */
    private val shutterKeys = MutableSharedFlow<Unit>(extraBufferCapacity = 1)

    /**
     * How far the phone is turned clockwise from upright, in steps of 90°. The screen stays in
     * portrait; the controls turn their icons by this much so they read upright, like a camera.
     */
    private val deviceTurn = MutableStateFlow(0)

    private val orientationListener by lazy {
        object : OrientationEventListener(this) {
            override fun onOrientationChanged(orientation: Int) {
                if (orientation == ORIENTATION_UNKNOWN) return
                val rotation = when (orientation) {
                    in 45 until 135 -> Surface.ROTATION_270
                    in 135 until 225 -> Surface.ROTATION_180
                    in 225 until 315 -> Surface.ROTATION_90
                    else -> Surface.ROTATION_0
                }
                camera.setTargetRotation(rotation)
                deviceTurn.value = DeviceTurn.next(deviceTurn.value, orientation)
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // bake the looks' colour LUTs in the background, so the first switch to one doesn't stall
        Presets.warmUp()
        // The canvas is near-black: light status and navigation icons, or the clock vanishes into it.
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
        )
        setContent {
            MaterialTheme(
                colorScheme = darkColorScheme(
                    primary = Accent,
                    onPrimary = OnAccent,
                    surface = UiSurface,
                    onSurface = Silver,
                    background = Body,
                ),
            ) { AppContent() }
        }
    }

    @Composable
    private fun AppContent() {
        var granted by remember { mutableStateOf(hasCameraPermission()) }
        var asked by remember { mutableStateOf(false) }
        val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
            granted = it
            asked = true
        }
        LaunchedEffect(Unit) {
            if (!granted) launcher.launch(Manifest.permission.CAMERA)
        }
        if (granted) {
            CameraScreen(camera, settings, luts, shutterKeys, deviceTurn)
        } else {
            PermissionScreen(
                showSettings = asked,
                onRequest = { launcher.launch(Manifest.permission.CAMERA) },
                onOpenSettings = {
                    startActivity(
                        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null))
                    )
                },
            )
        }
    }

    private fun hasCameraPermission() =
        ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED

    override fun onStart() {
        super.onStart()
        if (orientationListener.canDetectOrientation()) orientationListener.enable()
    }

    override fun onStop() {
        orientationListener.disable()
        settings.flush()
        super.onStop()
    }

    override fun onDestroy() {
        if (isFinishing) camera.shutdown()
        super.onDestroy()
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (keyCode == KeyEvent.KEYCODE_VOLUME_DOWN || keyCode == KeyEvent.KEYCODE_VOLUME_UP) {
            if (event.repeatCount == 0 && hasCameraPermission()) shutterKeys.tryEmit(Unit)
            return true
        }
        return super.onKeyDown(keyCode, event)
    }
}
