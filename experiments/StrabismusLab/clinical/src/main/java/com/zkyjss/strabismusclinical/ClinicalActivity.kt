package com.zkyjss.strabismusclinical

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import android.provider.Settings
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.SystemBarStyle
import androidx.compose.ui.graphics.toArgb
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.zkyjss.eyeproject.core.designsystem.theme.EyeClinical as Ink
import com.zkyjss.eyeproject.strabismuslab.ClinicalS1
import kotlinx.coroutines.delay

class ClinicalActivity : ComponentActivity() {
    private val model: ClinicalViewModel by viewModels()
    private lateinit var cues: ClinicalCues
    private var beforeCapture: Float? = null

    private fun maximumBrightness(): Float {
        val params = window.attributes
        val before = params.screenBrightness
        if (beforeCapture == null) beforeCapture = before
        if (before != WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_FULL) {
            params.screenBrightness = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_FULL
            window.attributes = params
        }
        return before
    }

    private fun restoreBrightness() {
        val before = beforeCapture ?: return
        window.attributes = window.attributes.apply { screenBrightness = before }
        beforeCapture = null
    }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Ink.black.toArgb()),
            navigationBarStyle = SystemBarStyle.dark(Ink.black.toArgb()),
        )
        if (android.os.Build.VERSION.SDK_INT >= 29) window.isNavigationBarContrastEnforced = false
        ClinicalInput.configure(intent)
        cues = ClinicalCues(this)
        setContent {
            MaterialTheme(colorScheme = darkColorScheme(
                background = Ink.canvas, surface = Ink.surface, primary = Ink.accent,
                onPrimary = Ink.onAccent, onSurface = Ink.primary, onBackground = Ink.primary,
            )) { ClinicalApp() }
        }
    }

    override fun onPause() {
        restoreBrightness()
        model.interrupt("BACKGROUND")
        cues.hush()
        super.onPause()
    }

    override fun onDestroy() {
        cues.close()
        super.onDestroy()
    }

    @Composable
    private fun ClinicalApp() {
        val state by model.ui.collectAsStateWithLifecycle()
        var permissionInfo by remember { mutableStateOf(false) }
        var confirmNext by remember { mutableStateOf(false) }
        val camera = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { yes ->
            if (yes) model.prepare() else permissionInfo = true
        }
        val output = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) {
            if (it != null) model.export(it)
        }
        BackHandler(state.active || state.exporting || state.screen == Screen.SAVING) {
            if (state.active) model.interrupt("USER_STOP")
        }
        if (permissionInfo || confirmNext) {
            val settings = permissionInfo
            val dismiss = { permissionInfo = false; confirmNext = false }
            AlertDialog(onDismissRequest = dismiss, title = {
                Text(if (settings) "需要前置相机" else "结束本例？", style = Ink.heading)
            }, text = {
                Text(if (settings) "请在设置里允许相机访问。" else "本例还没有录满两条。已有记录会保留。", style = Ink.body)
            }, confirmButton = {
                TextButton(onClick = {
                    dismiss()
                    if (settings) startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
                    else model.next()
                }) { Text(if (settings) "打开设置" else "下一位", style = Ink.body) }
            }, dismissButton = { TextButton(onClick = dismiss) { Text("返回", style = Ink.body) } })
        }

        DisposableEffect(state.active, state.exporting, state.screen == Screen.SAVING) {
            if (state.active || state.exporting || state.screen == Screen.SAVING) {
                window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            }
            if (state.active) {
                maximumBrightness()
                model.attach(this@ClinicalActivity)
            }
            val capturing = state.active
            onDispose {
                if (capturing) {
                    model.detach()
                    restoreBrightness()
                }
                window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            }
        }
        var wasSaving by remember { mutableStateOf(false) }
        LaunchedEffect(state.screen) {
            if (state.screen == Screen.SAVING || state.screen == Screen.RUN) wasSaving = true
            if (state.screen == Screen.GUIDE) cues.guide()
            if (state.screen == Screen.RUN) cues.begin()
            if (state.screen == Screen.DESK || state.screen == Screen.STORED) {
                if (wasSaving) cues.saved(state.visit.completed, state.message.isEmpty()) else cues.hush()
                wasSaving = false
            }
        }
        LaunchedEffect(state.guide.hint, state.screen) {
            if (state.screen == Screen.GUIDE) {
                delay(if (state.guide.ready) 450L else 1050L)
                cues.hint(state.guide.hint, state.guide.ready)
            }
        }
        Box(Modifier.fillMaxSize().background(if (state.active) Ink.black else Ink.canvas).safeDrawingPadding()) {
            when (state.screen) {
                Screen.GUIDE, Screen.RUN -> {
                    var elapsed by remember(state.pressedMs) { mutableLongStateOf(-1L) }
                    LaunchedEffect(state.pressedMs) {
                        var lastNumber = ClinicalS1.countdown(0L)
                        var locked = false
                        while (true) {
                            withFrameNanos {
                                val now = SystemClock.elapsedRealtime()
                                if (state.pressedMs >= 0L) {
                                    elapsed = now - state.pressedMs
                                    val digit = ClinicalS1.countdown(elapsed)
                                    if (digit in 1 until lastNumber) {
                                        cues.tick()
                                        lastNumber = digit
                                    }
                                    if (!locked && digit == 0) {
                                        model.lockExposure()
                                        cues.startLight()
                                        locked = true
                                    }
                                }
                                if (hasWindowFocus()) model.tick(now, maximumBrightness().toDouble())
                            }
                        }
                    }
                    CaptureScreen(state, elapsed, model::start) { model.interrupt("USER_STOP") }
                }
                Screen.SAVING -> Saving("正在保存")
                Screen.DESK, Screen.STORED -> {
                    if (state.exporting) Saving("正在导出") else
                        DeskScreen(state, model::correction, model::register, prepare = {
                            if (ContextCompat.checkSelfPermission(this@ClinicalActivity, Manifest.permission.CAMERA) ==
                                PackageManager.PERMISSION_GRANTED || ClinicalInput.test) model.prepare()
                            else camera.launch(Manifest.permission.CAMERA)
                        }, next = {
                            if (state.visit.completed == 2) model.next() else confirmNext = true
                        }, export = { output.launch("ClinicalS1-${System.currentTimeMillis()}.zip") })
                }
            }
        }
    }
}

@Composable
private fun Saving(message: String) {
    Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
        CircularProgressIndicator(color = Ink.accent)
        Spacer(Modifier.height(20.dp))
        Text(message, style = Ink.heading)
    }
}
