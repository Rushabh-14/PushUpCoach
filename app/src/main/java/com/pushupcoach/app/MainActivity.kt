package com.pushupcoach.app

import android.Manifest
import android.content.pm.PackageManager
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import java.util.concurrent.Executors
import kotlin.math.max

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme {
                AppRoot()
            }
        }
    }
}

@Composable
fun AppRoot() {
    val context = LocalContext.current
    var hasPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(
                context, Manifest.permission.CAMERA
            ) == PackageManager.PERMISSION_GRANTED
        )
    }
    val launcher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted -> hasPermission = granted }

    if (hasPermission) {
        CameraScreen()
    } else {
        Column(
            modifier = Modifier.fillMaxSize().padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            Text("PushUp Coach needs the camera to count your push-ups.")
            Text(
                "Video stays on your phone and is never uploaded.",
                modifier = Modifier.padding(top = 8.dp, bottom = 24.dp)
            )
            Button(onClick = { launcher.launch(Manifest.permission.CAMERA) }) {
                Text("Allow camera")
            }
        }
    }
}

@Composable
fun CameraScreen() {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var useFront by remember { mutableStateOf(true) }

    val poseState = remember { mutableStateOf<PoseFrame?>(null) }
    val repState = remember { mutableStateOf(RepState()) }
    val repCounter = remember { RepCounter() }
    val detector = remember {
        PoseDetector(context) { frame ->
            poseState.value = frame
            repState.value = repCounter.update(frame)
        }
    }
    val executor = remember { Executors.newSingleThreadExecutor() }

    DisposableEffect(Unit) {
        onDispose {
            detector.close()
            executor.shutdown()
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = { ctx -> PreviewView(ctx) },
            update = { previewView ->
                val frontSelected = useFront
                val providerFuture = ProcessCameraProvider.getInstance(context)
                providerFuture.addListener({
                    val provider = providerFuture.get()

                    val preview = Preview.Builder().build().also {
                        it.setSurfaceProvider(previewView.surfaceProvider)
                    }
                    val analysis = ImageAnalysis.Builder()
                        .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                        .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888)
                        .build()
                    analysis.setAnalyzer(executor) { proxy ->
                        detector.analyze(proxy, frontSelected)
                    }

                    val selector = if (frontSelected) {
                        CameraSelector.DEFAULT_FRONT_CAMERA
                    } else {
                        CameraSelector.DEFAULT_BACK_CAMERA
                    }
                    try {
                        provider.unbindAll()
                        provider.bindToLifecycle(lifecycleOwner, selector, preview, analysis)
                    } catch (e: Exception) {
                        e.printStackTrace()
                    }
                }, ContextCompat.getMainExecutor(context))
            }
        )

        SkeletonOverlay(poseState)
        StatusText(poseState, detector, Modifier.align(Alignment.TopStart))
        RepOverlay(repState, Modifier.align(Alignment.TopCenter).padding(top = 56.dp))

        Row(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(24.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Button(onClick = { useFront = !useFront }) {
                Text("Flip camera")
            }
            Button(onClick = {
                repCounter.reset()
                repState.value = RepState()
            }) {
                Text("Reset")
            }
        }
    }
}

@Composable
fun StatusText(poseState: State<PoseFrame?>, detector: PoseDetector, modifier: Modifier) {
    val frame = poseState.value
    val text = detector.initError
        ?: if (frame != null) {
            "Body detected | ${frame.fps} FPS | ${frame.latencyMs} ms | ${detector.delegateName}"
        } else {
            "No body detected | ${detector.delegateName}"
        }
    Text(
        text = text,
        color = Color.White,
        modifier = modifier.padding(16.dp)
    )
}

// Pairs of joint numbers that are connected by a "bone" (MediaPipe numbering).
private val BONES = listOf(
    11 to 12, 11 to 13, 13 to 15, 12 to 14, 14 to 16,   // shoulders and arms
    11 to 23, 12 to 24, 23 to 24,                       // torso
    23 to 25, 25 to 27, 24 to 26, 26 to 28,             // legs
    27 to 29, 29 to 31, 27 to 31, 28 to 30, 30 to 32, 28 to 32 // feet
)

@Composable
fun SkeletonOverlay(poseState: State<PoseFrame?>) {
    Canvas(modifier = Modifier.fillMaxSize()) {
        val frame = poseState.value ?: return@Canvas

        // The preview fills the screen and crops the edges (FILL_CENTER),
        // so we map the 0..1 coordinates the same way.
        val scale = max(size.width / frame.imageWidth, size.height / frame.imageHeight)
        val offsetX = (size.width - frame.imageWidth * scale) / 2f
        val offsetY = (size.height - frame.imageHeight * scale) / 2f

        fun toScreen(j: Joint) = Offset(
            j.x * frame.imageWidth * scale + offsetX,
            j.y * frame.imageHeight * scale + offsetY
        )

        val minVisibility = 0.5f
        for ((a, b) in BONES) {
            val ja = frame.joints.getOrNull(a) ?: continue
            val jb = frame.joints.getOrNull(b) ?: continue
            if (ja.visibility < minVisibility || jb.visibility < minVisibility) continue
            drawLine(
                color = Color(0xFF00E676),
                start = toScreen(ja),
                end = toScreen(jb),
                strokeWidth = 8f
            )
        }
        for (index in listOf(0) + (11..32)) {
            val j = frame.joints.getOrNull(index) ?: continue
            if (j.visibility < minVisibility) continue
            drawCircle(
                color = Color(0xFFFF5252),
                radius = 10f,
                center = toScreen(j)
            )
        }
    }
}

@Composable
fun RepOverlay(repState: State<RepState>, modifier: Modifier) {
    val st = repState.value
    Column(
        modifier = modifier
            .background(Color(0x99000000), RoundedCornerShape(16.dp))
            .padding(horizontal = 24.dp, vertical = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(
            text = "${st.reps}",
            color = Color.White,
            fontSize = 72.sp,
            fontWeight = FontWeight.Bold
        )
        Text(text = "push-ups", color = Color.White)
        Text(
            text = st.message,
            color = Color(0xFF00E676),
            modifier = Modifier.padding(top = 6.dp)
        )
        Text(
            text = "Elbow angle: ${st.elbowAngle?.let { "$it°" } ?: "--"}   Partial: ${st.partialReps}",
            color = Color.White,
            fontSize = 12.sp,
            modifier = Modifier.padding(top = 4.dp)
        )
    }
}
