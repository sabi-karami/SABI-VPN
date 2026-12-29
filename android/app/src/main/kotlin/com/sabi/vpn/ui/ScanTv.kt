package com.sabi.vpn.ui

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.SurfaceTexture
import android.view.TextureView
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import com.sabi.vpn.link.LinkAddress
import com.sabi.vpn.link.QrRead
import com.sabi.vpn.ui.theme.Tone
import com.sabi.vpn.ui.theme.Type
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Settings, Link a TV: the camera, looking for the code on a television. A
 * phone on the television's Wi-Fi can use its own camera app instead; one
 * that is not has to scan it here, since the page that code opens is on a
 * network it has yet to join.
 */
@Composable
fun ScanTv(open: Boolean, onClose: () -> Unit, onFound: (LinkAddress) -> Unit) {
    if (!open) return
    val ctx = LocalContext.current
    var allowed by remember { mutableStateOf(
        ContextCompat.checkSelfPermission(ctx, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) }
    var said by remember { mutableStateOf("") }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        allowed = ok
        if (!ok) said = "SABI-VPN needs the camera to read the code. On the TV's own Wi-Fi, this phone's camera app can " +
            "read it instead."
    }
    LaunchedEffect(Unit) { if (!allowed) ask.launch(Manifest.permission.CAMERA) }
    BackHandler(onBack = onClose)
    Column(Modifier.fillMaxSize().background(Tone.bg).tap { }.statusBarsPadding().navigationBarsPadding()
        .padding(horizontal = 20.dp)) {
        Row(Modifier.fillMaxWidth().padding(top = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Scan the code on the TV", style = Type.title.copy(fontSize = 22.sp), modifier = Modifier.weight(1f))
            RoundClose(onClose)
        }
        Spacer(Modifier.height(10.dp))
        Text("On the TV, open SABI-VPN. It shows a code until an account is linked; after that, it is under Settings, " +
            "Accounts, Link your phone.", style = Type.body)
        Spacer(Modifier.height(22.dp))
        val shape = RoundedCornerShape(22.dp)
        Box(Modifier.fillMaxWidth().aspectRatio(0.82f).clip(shape).background(Tone.card)
            .border(1.dp, Tone.border, shape)) {
            if (allowed) AndroidView(factory = { c ->
                ScanView(c, onBroken = { said = "This phone's camera did not open. Close other apps that use it." }) { text ->
                    val at = LinkAddress.scanned(text)
                    if (at == null) said = "That code is not from SABI-VPN on a TV."
                    at?.let(onFound)
                    at != null
                }
            }, modifier = Modifier.fillMaxSize())
        }
        SaidLine(said)
        if (!allowed && said.isNotEmpty()) {
            Spacer(Modifier.height(14.dp))
            Btn("Allow the camera", { ask.launch(Manifest.permission.CAMERA) })
        }
    }
}

/**
 * The preview, and each frame looked at for a code. Android's first camera
 * API: a preview and its brightness plane are all this needs, and every
 * phone still answers it.
 */
@Suppress("DEPRECATION")
private class ScanView(
    ctx: Context, private val onBroken: () -> Unit,
    /** Says whether it was the one wanted; if not, the looking goes on. */
    private val onText: (String) -> Boolean,
) : TextureView(ctx), TextureView.SurfaceTextureListener {

    private var camera: android.hardware.Camera? = null
    private val reader = Executors.newSingleThreadExecutor()
    private val reading = AtomicBoolean(false)
    private var found = false

    init { surfaceTextureListener = this }

    override fun onSurfaceTextureAvailable(st: SurfaceTexture, w: Int, h: Int) {
        try {
            val c = android.hardware.Camera.open() ?: return onBroken()
            camera = c
            val p = c.parameters
            // Enough for a code across a room, and quick to read.
            val size = p.supportedPreviewSizes.filter { it.width <= 1920 }.minByOrNull {
                kotlin.math.abs(it.width * it.height - 1280 * 720) } ?: p.previewSize
            p.setPreviewSize(size.width, size.height)
            val focus = android.hardware.Camera.Parameters.FOCUS_MODE_CONTINUOUS_PICTURE
            if (focus in p.supportedFocusModes.orEmpty()) p.focusMode = focus
            c.parameters = p
            c.setDisplayOrientation(90)
            fit(w, h, size.height, size.width)
            c.setPreviewTexture(st)
            c.setPreviewCallback { grey, _ ->
                if (grey == null || found || !reading.compareAndSet(false, true)) return@setPreviewCallback
                reader.execute {
                    val text = QrRead.read(grey, size.width, size.height)
                    reading.set(false)
                    if (text != null) post { if (!found) found = onText(text) }
                }
            }
            c.startPreview()
        } catch (e: Exception) {
            onBroken()
        }
    }

    /** Fills the frame with the picture, cut at its edges rather than stretched. */
    private fun fit(w: Int, h: Int, pw: Int, ph: Int) {
        val k = maxOf(w / pw.toFloat(), h / ph.toFloat())
        setTransform(android.graphics.Matrix().apply {
            setScale(pw * k / w, ph * k / h, w / 2f, h / 2f)
        })
    }

    override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, w: Int, h: Int) = Unit
    override fun onSurfaceTextureUpdated(st: SurfaceTexture) = Unit
    override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean {
        camera?.let { c -> try { c.setPreviewCallback(null); c.stopPreview() } catch (e: Exception) { }; c.release() }
        camera = null
        reader.shutdown()
        return true
    }
}
