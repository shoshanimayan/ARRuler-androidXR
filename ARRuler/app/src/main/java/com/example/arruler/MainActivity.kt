package com.example.arruler

import android.content.pm.PackageManager
import android.os.Bundle
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import androidx.xr.compose.platform.LocalSession
import androidx.xr.compose.spatial.Subspace
import androidx.xr.compose.subspace.SpatialPanel
import androidx.xr.compose.subspace.layout.SubspaceModifier
import androidx.xr.compose.subspace.layout.height
import androidx.xr.compose.subspace.layout.width
import androidx.xr.runtime.DeviceTrackingMode
import androidx.xr.runtime.HandTrackingMode
import com.example.arruler.component.ArRulerManager

class MainActivity : ComponentActivity() {

    companion object {
        private const val TAG = "ArRulerMain"
    }

    private var permissionsGranted by mutableStateOf(false)
    private var statusText by mutableStateOf("Checking XR permissions...")

    private val requiredPermissions = arrayOf(
        "android.permission.HAND_TRACKING",
        "android.permission.SCENE_UNDERSTANDING_COARSE"
    )

    private val requestPermissionsLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { results ->
            Log.d(TAG, "Permission results: $results")
            val handGranted = results["android.permission.HAND_TRACKING"] == true
            val sceneGranted = results["android.permission.SCENE_UNDERSTANDING_COARSE"] == true
            permissionsGranted = handGranted && sceneGranted
            if (!permissionsGranted) {
                statusText = "Missing permissions: hand=$handGranted, scene=$sceneGranted"
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val alreadyGranted = requiredPermissions.all {
            ContextCompat.checkSelfPermission(this, it) == PackageManager.PERMISSION_GRANTED
        }
        if (alreadyGranted) {
            permissionsGranted = true
            statusText = "Permissions granted. Starting XR..."
        } else {
            statusText = "Requesting XR permissions..."
            requestPermissionsLauncher.launch(requiredPermissions)
        }

        setContent {
            Subspace {
                val xrSession = LocalSession.current
                var rulerManager by remember { mutableStateOf<ArRulerManager?>(null) }

                LaunchedEffect(xrSession, permissionsGranted) {
                    if (xrSession == null) {
                        statusText = "Waiting for XR Session..."
                        return@LaunchedEffect
                    }
                    if (!permissionsGranted) return@LaunchedEffect

                    try {
                        xrSession.configure(
                            xrSession.config.copy(
                                handTracking = HandTrackingMode.BOTH,
                                deviceTracking = DeviceTrackingMode.SPATIAL
                            )
                        )
                        statusText = "Initializing custom mesh ruler..."
                        val manager = ArRulerManager(
                            context = this@MainActivity,
                            session = xrSession,
                            scope = lifecycleScope,
                            onStatusUpdate = { updated -> statusText = updated }
                        )
                        manager.initialize()
                        manager.startTracking()
                        rulerManager = manager
                        statusText = "Pinch (left or right hand) to start measuring."
                        Log.d(TAG, "ArRulerManager started successfully")
                    } catch (e: Exception) {
                        Log.e(TAG, "XR setup failed", e)
                        statusText = "Setup failed: ${e.message ?: e::class.simpleName}"
                    }
                }

                DisposableEffect(Unit) {
                    onDispose {
                        rulerManager?.stopTracking()
                    }
                }

                SpatialPanel(
                    modifier = SubspaceModifier
                        .width(460.dp)
                        .height(260.dp)
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(Color(0xEE181A20))
                            .padding(24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center
                    ) {
                        Text(
                            text = "XREAL Aura AR Ruler",
                            color = Color.White,
                            style = MaterialTheme.typography.headlineSmall
                        )
                        Text(
                            text = statusText,
                            color = Color(0xFFCCCCCC),
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.padding(top = 12.dp)
                        )
                    }
                }
            }
        }
    }
}