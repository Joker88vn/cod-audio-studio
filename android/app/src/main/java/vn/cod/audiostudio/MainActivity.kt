@file:OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)

package vn.cod.audiostudio

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.ViewGroup
import android.view.WindowManager
import android.webkit.ValueCallback
import android.webkit.WebView
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

private val Bg = Color(0xFF11151E)
private val CardBg = Color(0xFF1B2230)
private val Accent = Color(0xFF7264DF)
private val Muted = Color(0xFFA9B5C9)
private val Good = Color(0xFF7EE2A8)
private val Bad = Color(0xFFFF9A8A)
private val Warn = Color(0xFFB8574A)

class Item(val src: Uri, val name: String) {
    var state by mutableStateOf("Chờ xử lý")
    var out by mutableStateOf<Uri?>(null)
    var up by mutableStateOf("")
    var upOk by mutableStateOf<Boolean?>(null)
}

class MainActivity : ComponentActivity() {
    private lateinit var webView: WebView
    private lateinit var suno: SunoAutomator
    private val items = mutableStateListOf<Item>()
    private var running by mutableStateOf(false)
    private var uploading by mutableStateOf(false)
    private var pause by mutableStateOf<PauseInfo?>(null)
    private var msg by mutableStateOf("")
    private var tab by mutableIntStateOf(0)
    private var speed by mutableIntStateOf(2)
    private var pitch by mutableIntStateOf(12)
    private var rights by mutableStateOf(false)
    private var autoUpload by mutableStateOf(true)
    private var confirmFirst by mutableStateOf(true)
    private var webViewNote by mutableStateOf<String?>(null)
    private var webViewOld = false
    private var manualCallback: ValueCallback<Array<Uri>>? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val prefs = getSharedPreferences("cod", Context.MODE_PRIVATE)
        speed = prefs.getInt("speed", 2).takeIf { it in listOf(1, 2, 4) } ?: 2
        pitch = prefs.getInt("pitch", 12).coerceIn(-12, 12)

        webView = WebView(this)
        suno = SunoAutomator(this, webView)
        suno.onPause = { pause = it }
        suno.loadSuno()
        val wv = androidx.webkit.WebViewCompat.getCurrentWebViewPackage(this)
        val major = wv?.versionName?.substringBefore('.')?.toIntOrNull() ?: 0
        webViewOld = major in 1..119
        webViewNote = "WebView ${wv?.versionName ?: "?"}"
        if (webViewOld) webViewNote = "WebView của máy đã cũ (bản ${wv?.versionName}) nên Suno chạy chậm. Cập nhật \"Android System WebView\" hoặc chọn Chrome trong Tuỳ chọn nhà phát triển → Triển khai WebView."

        setContent {
            val manualPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
                manualCallback?.onReceiveValue(uri?.let { arrayOf(it) }); manualCallback = null
            }
            val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
                for (u in uris) if (items.size < 10 && items.none { it.src == u }) items.add(Item(u, AudioProcessor.displayName(this, u)))
                if (uris.size + items.size > 10) msg = "Tối đa 10 bài."
            }
            LaunchedEffect(Unit) { suno.onManualChooser = { cb -> manualCallback = cb; manualPicker.launch(arrayOf("audio/*")) } }
            LaunchedEffect(speed, pitch) { prefs.edit().putInt("speed", speed).putInt("pitch", pitch).apply() }
            BackHandler(enabled = tab == 1 && webView.canGoBack()) { webView.goBack() }

            MaterialTheme(colorScheme = darkColorScheme(primary = Accent, background = Bg, surface = CardBg)) {
                Column(Modifier.fillMaxSize().background(Bg).systemBarsPadding()) {
                    Column(Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) {
                        Text("COD AUDIO STUDIO", fontSize = 24.sp, fontWeight = FontWeight.Bold, color = Color.White)
                        Text("Batch processor + Suno auto upload / Android / v1.2.1", color = Muted, fontSize = 13.sp)
                    }
                    TabRow(selectedTabIndex = tab, containerColor = Bg, contentColor = Color.White) {
                        Tab(tab == 0, { if (!uploading) tab = 0 }, text = { Text("Xử lý") })
                        Tab(tab == 1, { tab = 1 }, text = { Text("Suno") })
                    }
                    pause?.let { PauseCard(it) }
                    // WebView luôn gắn trong giao diện (không tháo ra khi đổi tab) để Suno không phải vẽ/tải lại
                    Box(Modifier.weight(1f).fillMaxWidth()) {
                        SunoTab()
                        if (tab == 0) Box(Modifier.fillMaxSize().background(Bg)) { ProcessTab { picker.launch(arrayOf("audio/*")) } }
                    }
                }
            }
        }
    }

    @Composable
    private fun PauseCard(p: PauseInfo) {
        Column(Modifier.fillMaxWidth().padding(10.dp).background(Color(0xFF3B2F14), RoundedCornerShape(12.dp)).padding(12.dp)) {
            Text(p.message, color = Color(0xFFFFE3A3), fontSize = 15.sp)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                if (p.kind != "captcha") Button({ suno.resume("continue") }) { Text("Tiếp tục / Đã xong") }
                if (p.kind == "stuck") OutlinedButton({ suno.resume("skip") }) { Text("Bỏ qua") }
                Button({ suno.stop() }, colors = ButtonDefaults.buttonColors(containerColor = Warn)) { Text("Dừng") }
                if (tab == 0) OutlinedButton({ tab = 1 }) { Text("Xem Suno") }
            }
        }
    }

    @Composable
    private fun ProcessTab(onPick: () -> Unit) {
        val busy = running || uploading
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Panel {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("SPEED", color = Color(0xFFBCB4FF), fontWeight = FontWeight.Bold, modifier = Modifier.width(70.dp))
                    SingleChoiceSegmentedButtonRow {
                        listOf(1, 2, 4).forEachIndexed { i, v ->
                            SegmentedButton(selected = speed == v, onClick = { speed = v }, enabled = !busy,
                                shape = SegmentedButtonDefaults.itemShape(i, 3)) { Text("$v×") }
                        }
                    }
                }
                Spacer(Modifier.height(10.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("PITCH ${sign(pitch)} ST", color = Color(0xFFBCB4FF), fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                    TextButton({ speed = 2; pitch = 12 }, enabled = !busy) { Text("Mặc định") }
                }
                Slider(value = pitch.toFloat(), onValueChange = { pitch = it.roundToInt() }, valueRange = -12f..12f, steps = 23, enabled = !busy)
                Row { Text("-12", color = Muted, fontSize = 12.sp); Spacer(Modifier.weight(1f)); Text("0", color = Muted, fontSize = 12.sp); Spacer(Modifier.weight(1f)); Text("+12", color = Muted, fontSize = 12.sp) }
                Text(if (speed == 1 && pitch == 0) "Giữ nguyên tốc độ và cao độ — chỉ chuyển sang WAV." else "Tốc độ ${speed}× · cao độ ${sign(pitch)} nửa cung (chỉnh độc lập)", color = Muted, fontSize = 13.sp)
                Text("WAV · 44.1 kHz · Stereo · 16 bit · lưu ở Music/COD Audio Studio", color = Muted, fontSize = 13.sp)
            }
            Panel {
                Button(onPick, enabled = !busy && items.size < 10, modifier = Modifier.fillMaxWidth()) { Text("Chọn bài nhạc (tối đa 10) — ${items.size}/10") }
                for (it in items) ItemRow(it)
            }
            Panel {
                CheckRow(rights, { rights = it }, "Tôi có quyền sử dụng các bản nhạc này và đồng ý với điều khoản upload của Suno cho các bài này (app sẽ tự tick ô xác nhận của Suno).")
                CheckRow(autoUpload, { autoUpload = it }, "Tự động upload lên Suno sau khi xử lý xong")
                CheckRow(confirmFirst, { confirmFirst = it }, "Dừng sau bài đầu tiên để kiểm tra trên Suno")
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Button({ start() }, enabled = !busy && rights && items.isNotEmpty()) { Text("START — Xử lý + Upload", fontWeight = FontWeight.Bold) }
                    OutlinedButton({ upload(items.filter { it.out != null && it.upOk != true }) },
                        enabled = !busy && rights && items.any { it.out != null && it.upOk != true }) { Text("Upload lại bài lỗi") }
                    Button({ suno.stop() }, enabled = uploading, colors = ButtonDefaults.buttonColors(containerColor = Warn)) { Text("Dừng upload") }
                    OutlinedButton({ items.clear(); msg = "" }, enabled = !busy) { Text("Xóa danh sách") }
                }
                if (msg.isNotEmpty()) Text(msg, color = Muted)
            }
            Text("Lần đầu: mở tab Suno và đăng nhập. Khi upload, app tự chuyển sang tab Suno, tự bấm Upload Audio, chọn file, tick xác nhận và bấm Upload. Gặp captcha hoặc chỗ không nhận ra, app dừng và báo anh.", color = Muted, fontSize = 13.sp)
        }
    }

    @Composable
    private fun ItemRow(i: Item) {
        Column(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
            HorizontalDivider(color = Color(0xFF303B4C))
            Text(i.name, color = Color.White, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 6.dp))
            Text(i.state, color = Muted, fontSize = 13.sp)
            if (i.up.isNotEmpty()) Text("Suno: ${i.up}", fontSize = 13.sp, color = when (i.upOk) { true -> Good; false -> Bad; else -> Muted })
            i.out?.let { out ->
                TextButton({
                    startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply {
                        type = "audio/wav"; putExtra(Intent.EXTRA_STREAM, out); addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }, "Chia sẻ WAV"))
                }) { Text("Chia sẻ / mở bằng app khác") }
            }
        }
    }

    @Composable
    private fun SunoTab() {
        Column(Modifier.fillMaxSize()) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                TextButton({ webView.loadUrl(CREATE_URL) }) { Text("Trang Create") }
                TextButton({ webView.reload() }) { Text("Tải lại") }
                if (!uploading) TextButton({ tab = 0 }) { Text("← Danh sách") }
            }
            webViewNote?.let { Text(it, color = if (webViewOld) Bad else Muted, fontSize = 12.sp, modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp)) }
            AndroidView(
                factory = { (webView.parent as? ViewGroup)?.removeView(webView); webView },
                update = { it.visibility = if (tab == 1) android.view.View.VISIBLE else android.view.View.INVISIBLE },
                modifier = Modifier.fillMaxSize()
            )
        }
    }

    @Composable
    private fun Panel(content: @Composable ColumnScope.() -> Unit) {
        Column(Modifier.fillMaxWidth().background(CardBg, RoundedCornerShape(14.dp)).padding(14.dp), content = content)
    }

    @Composable
    private fun CheckRow(v: Boolean, on: (Boolean) -> Unit, label: String) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Checkbox(v, on, enabled = !(running || uploading))
            Text(label, color = Color.White, fontSize = 14.sp)
        }
    }

    private fun sign(n: Int) = (if (n > 0) "+" else "") + n

    private fun keepAwake(on: Boolean) {
        if (on) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    private fun start() = lifecycleScope.launch {
        running = true; keepAwake(true)
        for (i in items) { i.out = null; i.up = ""; i.upOk = null; i.state = "Chờ xử lý" }
        val sp = speed; val pt = pitch
        for (i in items) {
            i.state = "Đang xử lý…"
            try {
                val out = withContext(Dispatchers.Default) {
                    AudioProcessor.process(this@MainActivity, i.src, i.name, sp, pt) { p -> lifecycleScope.launch { i.state = "Đang xử lý… $p%" } }
                }
                i.out = out
                i.state = "Đã lưu WAV (${sp}× / ${sign(pt)})"
            } catch (e: Throwable) {
                i.state = "Lỗi: ${e.message}"
            }
        }
        running = false
        msg = "Đã xử lý xong. WAV lưu ở Music/COD Audio Studio."
        if (autoUpload) upload(items.filter { it.out != null }).join() else keepAwake(false)
    }

    private fun upload(list: List<Item>) = lifecycleScope.launch {
        if (list.isEmpty()) { msg = "Không có bài nào để upload."; return@launch }
        uploading = true; keepAwake(true); tab = 1
        for (i in list) { i.up = "Chờ upload"; i.upOk = null }
        try {
            suno.run(list.map { it.src.toString() to it.out!! }, confirmFirst) { key, text, ok ->
                list.firstOrNull { it.src.toString() == key }?.let { it.up = text; it.upOk = ok }
            }
            msg = "Upload xong: ${list.count { it.upOk == true }}/${list.size} bài. Kiểm tra trong Library của Suno."
        } finally {
            uploading = false; pause = null; keepAwake(false); tab = 0
        }
    }

    override fun onDestroy() { webView.destroy(); super.onDestroy() }
}
