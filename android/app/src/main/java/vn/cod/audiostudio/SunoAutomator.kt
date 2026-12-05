package vn.cod.audiostudio

import android.annotation.SuppressLint
import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.net.Uri
import android.os.Environment
import android.os.SystemClock
import android.provider.MediaStore
import android.view.MotionEvent
import android.webkit.CookieManager
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.webkit.WebSettingsCompat
import androidx.webkit.WebViewFeature
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import org.json.JSONObject
import org.json.JSONTokener
import kotlin.coroutines.resume
import kotlin.random.Random

const val CREATE_URL = "https://suno.com/create"

data class PauseInfo(val kind: String, val message: String)
data class UploadResult(val ok: Boolean, val manual: Boolean = false, val stopped: Boolean = false, val error: String? = null)

/** Tự động upload lên Suno trong WebView của app (không dùng API). */
class SunoAutomator(private val ctx: Context, val webView: WebView) {
    var onPause: (PauseInfo?) -> Unit = {}
    /** Mở trình chọn file thủ công khi anh tự bấm upload (không phải lúc app đang tự động) */
    var onManualChooser: (ValueCallback<Array<Uri>>) -> Unit = { it.onReceiveValue(null) }

    private var pendingFile: Uri? = null
    private var chooserUsed = false
    private var pageLoaded = false
    private var resume: CompletableDeferred<String>? = null
    @Volatile var stopRequested = false

    init { setup() }

    @SuppressLint("SetJavaScriptEnabled")
    private fun setup() {
        val s = webView.settings
        s.javaScriptEnabled = true
        s.domStorageEnabled = true
        s.mediaPlaybackRequiresUserGesture = false
        s.setSupportMultipleWindows(false)
        // vẽ trang mượt hơn: raster sẵn vùng ngoài màn hình, ưu tiên tiến trình render
        s.offscreenPreRaster = true
        s.cacheMode = android.webkit.WebSettings.LOAD_DEFAULT
        webView.setRendererPriorityPolicy(WebView.RENDERER_PRIORITY_IMPORTANT, false)
        webView.overScrollMode = android.view.View.OVER_SCROLL_NEVER
        // UA giống Chrome thường (bỏ "; wv") để Google/Suno cho đăng nhập
        s.userAgentString = s.userAgentString.replace("; wv", "").replace(Regex("Version/\\d+(\\.\\d+)* "), "")
        if (WebViewFeature.isFeatureSupported(WebViewFeature.REQUESTED_WITH_HEADER_ALLOW_LIST)) {
            WebSettingsCompat.setRequestedWithHeaderOriginAllowList(s, emptySet())
        }
        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(webView, true)
        webView.webViewClient = object : WebViewClient() {
            override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) { pageLoaded = false }
            override fun onPageFinished(view: WebView?, url: String?) { pageLoaded = true; CookieManager.getInstance().flush() }
        }
        webView.webChromeClient = object : WebChromeClient() {
            override fun onShowFileChooser(v: WebView?, cb: ValueCallback<Array<Uri>>, p: FileChooserParams?): Boolean {
                val f = pendingFile
                if (f != null) {
                    pendingFile = null
                    chooserUsed = true
                    cb.onReceiveValue(arrayOf(f))
                } else onManualChooser(cb)
                return true
            }
        }
    }

    fun loadSuno() { if (webView.url.isNullOrEmpty()) webView.loadUrl(CREATE_URL) }

    // ---------- tạm dừng / tiếp tục ----------
    private suspend fun waitUser(info: PauseInfo): String {
        val d = CompletableDeferred<String>()
        resume = d
        onPause(info)
        val a = d.await()
        resume = null
        onPause(null)
        return a
    }
    fun resume(action: String) { resume?.complete(action) }
    fun stop() { stopRequested = true; resume("stop") }

    // ---------- JS ----------
    private suspend fun evalRaw(js: String): String = suspendCancellableCoroutine { c ->
        webView.evaluateJavascript(js) { c.resume(it ?: "null") }
    }
    private suspend fun js(expr: String): Any? {
        evalRaw(PAGE_HELPERS)
        val raw = evalRaw("(function(){try{return JSON.stringify($expr);}catch(e){return null;}})()")
        val s = JSONTokener(raw).nextValue() as? String ?: return null
        return JSONTokener(s).nextValue().let { if (it == JSONObject.NULL) null else it }
    }
    private suspend fun jsBool(expr: String) = js(expr) == true
    private suspend fun jsInt(expr: String) = (js(expr) as? Number)?.toInt() ?: 0
    private suspend fun jsStr(expr: String) = js(expr) as? String ?: ""

    /** Chạm thật vào WebView tại toạ độ CSS (tính cả devicePixelRatio) */
    private suspend fun tap(pt: Any?): Boolean {
        val o = pt as? JSONObject ?: return false
        val dpr = o.optDouble("dpr", 1.0)
        val x = (o.getDouble("x") * dpr).toFloat()
        val y = (o.getDouble("y") * dpr).toFloat()
        val t = SystemClock.uptimeMillis()
        val down = MotionEvent.obtain(t, t, MotionEvent.ACTION_DOWN, x, y, 0)
        webView.dispatchTouchEvent(down); down.recycle()
        delay(70)
        val up = MotionEvent.obtain(t, SystemClock.uptimeMillis(), MotionEvent.ACTION_UP, x, y, 0)
        webView.dispatchTouchEvent(up); up.recycle()
        return true
    }
    private fun q(s: String) = JSONObject.quote(s)

    // ---------- log khi kẹt: lưu vào Download/COD Audio Studio logs ----------
    private suspend fun saveDebug(tag: String): String? = try {
        val stamp = System.currentTimeMillis()
        val bmp = Bitmap.createBitmap(webView.width.coerceAtLeast(1), webView.height.coerceAtLeast(1), Bitmap.Config.ARGB_8888)
        webView.draw(Canvas(bmp))
        val snap = (js("window.__cod.snapshot()") as? JSONObject)?.toString(2) ?: "{}"
        val dir = Environment.DIRECTORY_DOWNLOADS + "/COD Audio Studio logs"
        fun insert(name: String, mime: String): Uri? = ctx.contentResolver.insert(
            MediaStore.Downloads.EXTERNAL_CONTENT_URI,
            ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, name); put(MediaStore.Downloads.MIME_TYPE, mime)
                put(MediaStore.Downloads.RELATIVE_PATH, dir)
            })
        insert("${stamp}_$tag.png", "image/png")?.let { u -> ctx.contentResolver.openOutputStream(u)?.use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) } }
        insert("${stamp}_$tag.json", "application/json")?.let { u -> ctx.contentResolver.openOutputStream(u)?.use { it.write(snap.toByteArray()) } }
        "Download/COD Audio Studio logs/${stamp}_$tag"
    } catch (_: Throwable) { null }

    // ---------- các bước ----------
    private suspend fun openCreatePage() {
        pageLoaded = false
        if (webView.url?.contains("suno.com/create") == true) webView.reload() else webView.loadUrl(CREATE_URL)
        var i = 0
        while (!pageLoaded && i++ < 60) delay(500)
        delay(4000)
    }

    private suspend fun ensureLoggedIn(): Boolean {
        while (!stopRequested) {
            if (!jsBool("window.__cod.loggedOut()")) return true
            val a = waitUser(PauseInfo("login", "Chưa đăng nhập Suno. Anh đăng nhập ngay trong khung Suno bên dưới, xong bấm \"Tiếp tục\"."))
            if (a == "stop") return false
            openCreatePage()
        }
        return false
    }

    private suspend fun waitCaptcha() {
        if (!jsBool("window.__cod.captcha()")) return
        onPause(PauseInfo("captcha", "Suno đang hỏi captcha — anh giải trong khung Suno, app sẽ tự chạy tiếp."))
        var i = 0
        while (i++ < 600 && !stopRequested) {
            delay(1000)
            if (!jsBool("window.__cod.captcha()")) break
        }
        onPause(null)
    }

    private suspend fun uploadOne(file: Uri): UploadResult {
        openCreatePage()
        if (!ensureLoggedIn()) return UploadResult(false, stopped = true)

        // Bước 1: bấm Upload Audio → trình chọn file → app tự đưa file vào
        chooserUsed = false
        pendingFile = file
        try {
            var step = 0
            while (step++ < 6 && !chooserUsed && !stopRequested) {
                waitCaptcha()
                val btn = js("window.__cod.find(${q(OPEN_UPLOAD)}, ${q(DENY_OPEN)}, false)")
                    ?: js("window.__cod.find(${q(OPEN_AUDIO_MENU)}, null, false)")
                    ?: js("window.__cod.find(${q(PICK_FILE)}, ${q(DENY_OPEN)}, true)")
                if (btn != null) tap(btn)
                delay(1800)
            }
        } finally { pendingFile = null }
        if (stopRequested) return UploadResult(false, stopped = true)
        if (!chooserUsed) return stuck("Không tìm thấy nút Upload Audio của Suno.", "no-upload-button")

        // Bước 2: tick ô đồng ý, bấm Upload/Continue/Save trong hộp thoại
        val start = SystemClock.elapsedRealtime()
        var lastActivity = start
        var lastClick = 0L
        var clickedConfirm = false
        var sawDialog = false
        while (!stopRequested) {
            delay(1500)
            waitCaptcha()
            val notice = jsStr("window.__cod.notices()")
            if (ERROR_RE.containsMatchIn(notice)) return UploadResult(false, error = notice.take(200) + (saveDebug("error")?.let { " — log: $it" } ?: ""))
            val now = SystemClock.elapsedRealtime()
            val busy = BUSY_RE.containsMatchIn(notice)
            if (busy) lastActivity = now
            if (jsInt("window.__cod.dialogCount()") > 0) {
                sawDialog = true
                val box = js("window.__cod.uncheckedBox()")
                if (box != null) { tap(box); lastActivity = now; delay(600); continue }
                if (!busy && now - lastClick > 3500) {
                    val ok = js("window.__cod.find(${q(CONFIRM)}, ${q(DENY)}, true)")
                    if (ok != null) { tap(ok); clickedConfirm = true; lastClick = now; lastActivity = now; continue }
                }
            } else if (!busy && now - start > 5000 && (clickedConfirm || !sawDialog)) {
                return UploadResult(true)
            }
            if (now - lastActivity > 90_000) return stuck("Suno không phản hồi như dự kiến.", "timeout")
        }
        return UploadResult(false, stopped = true)
    }

    private suspend fun stuck(reason: String, tag: String): UploadResult {
        val log = saveDebug(tag)
        val a = waitUser(PauseInfo("stuck", "$reason Anh làm tay bước còn lại trong khung Suno (bấm Upload thì app tự chọn đúng file), xong bấm \"Đã xong\" hoặc \"Bỏ qua\"." + (log?.let { "\nLog: $it" } ?: "")))
        return when (a) {
            "continue" -> UploadResult(true, manual = true)
            "stop" -> UploadResult(false, stopped = true)
            else -> UploadResult(false, error = "Đã bỏ qua")
        }
    }

    /** Khi kẹt, nếu anh tự bấm Upload thì app vẫn đưa đúng file vào */
    private var currentFile: Uri? = null

    suspend fun run(files: List<Pair<String, Uri>>, confirmFirst: Boolean, onStatus: (String, String, Boolean?) -> Unit) {
        stopRequested = false
        var done = 0
        val prevManual = onManualChooser
        onManualChooser = { cb -> val f = currentFile; if (f != null) cb.onReceiveValue(arrayOf(f)) else prevManual(cb) }
        try {
            for ((i, item) in files.withIndex()) {
                val (key, uri) = item
                if (stopRequested) { onStatus(key, "Đã dừng", null); continue }
                onStatus(key, "Đang upload lên Suno…", null)
                currentFile = uri
                val r = try { uploadOne(uri) } catch (e: Throwable) { UploadResult(false, error = e.message) }
                currentFile = null
                if (r.stopped) { onStatus(key, "Đã dừng", null); continue }
                if (r.ok) onStatus(key, if (r.manual) "✔ Đã upload (anh làm tay)" else "✔ Đã upload lên Suno", true)
                else onStatus(key, "✖ Lỗi upload: ${r.error ?: ""}", false)
                done++
                if (r.ok && confirmFirst && done == 1 && files.size > 1) {
                    val a = waitUser(PauseInfo("check", "Bài đầu đã lên. Anh kiểm tra trong Library của Suno, ổn thì bấm \"Tiếp tục\" để upload các bài còn lại."))
                    if (a == "stop" || a == "skip") { stopRequested = true; continue }
                }
                if (i < files.size - 1 && !stopRequested) delay(8000L + Random.nextLong(7000))
            }
        } finally {
            onManualChooser = prevManual
        }
    }

    companion object {
        const val OPEN_UPLOAD = "^(\\+\\s*)?(upload( audio| file)?|tải lên( âm thanh)?)$"
        const val OPEN_AUDIO_MENU = "^(\\+\\s*)?(audio|âm thanh|add audio)$"
        const val PICK_FILE = "browse|choose file|select file|chọn file|chọn tệp|drag|drop"
        const val CONFIRM = "^(upload|continue|save|confirm|done|agree|accept|i agree|next|submit|ok|tiếp tục|lưu|xác nhận|đồng ý|tải lên|xong)\\b"
        const val DENY = "cancel|close|discard|remove|delete|record|back|create|generate|extend|cover|remix|hủy|xóa|đóng|tạo|ghi âm|trở lại"
        const val DENY_OPEN = "create|generate|extend|remix|record|ghi âm|tạo"
        val ERROR_RE = Regex("copyright|bản quyền|not allowed|isn.t allowed|failed|unable|too large|too long|limit reached|try again|lỗi|không thể", RegexOption.IGNORE_CASE)
        val BUSY_RE = Regex("uploading|processing|loading|\\d{1,3}\\s?%|đang tải|đang xử lý", RegexOption.IGNORE_CASE)

        val PAGE_HELPERS = """
(() => {
  if (window.__cod) return true;
  const vis = el => {
    if (!el || !el.getBoundingClientRect) return false;
    const r = el.getBoundingClientRect();
    if (r.width < 2 || r.height < 2) return false;
    const s = getComputedStyle(el);
    return s.visibility !== 'hidden' && s.display !== 'none' && Number(s.opacity) > 0.05;
  };
  const txt = el => ((el.innerText || '').trim() || el.getAttribute('aria-label') || el.title || '').replace(/\s+/g, ' ').trim();
  const disabled = el => el.disabled || el.getAttribute('aria-disabled') === 'true';
  const CLICKABLE = 'button,[role=button],[role=menuitem],[role=option],[role=tab],a,label';
  const dialogs = () => [...document.querySelectorAll('[role=dialog],[role=alertdialog],[aria-modal=true]')].filter(vis);
  const center = el => { el.scrollIntoView({block: 'center', inline: 'center'}); const r = el.getBoundingClientRect(); return {x: r.left + r.width / 2, y: r.top + r.height / 2, dpr: window.devicePixelRatio || 1, text: txt(el).slice(0, 60)}; };
  window.__cod = {
    find(patternSrc, denySrc, inDialog) {
      const re = new RegExp(patternSrc, 'i'), deny = denySrc ? new RegExp(denySrc, 'i') : null;
      const scopes = inDialog ? dialogs() : [document];
      const found = [];
      for (const sc of scopes) for (const el of sc.querySelectorAll(CLICKABLE)) {
        if (!vis(el) || disabled(el)) continue;
        const t = txt(el);
        if (!t || t.length > 40 || !re.test(t) || (deny && deny.test(t))) continue;
        found.push(el);
      }
      found.sort((a, b) => txt(a).length - txt(b).length);
      return found.length ? center(found[0]) : null;
    },
    dialogCount() { return dialogs().length; },
    uncheckedBox() {
      for (const d of dialogs()) for (const el of d.querySelectorAll('input[type=checkbox],[role=checkbox],[role=switch]')) {
        const on = el.type === 'checkbox' ? el.checked : el.getAttribute('aria-checked') === 'true';
        if (on || disabled(el)) continue;
        const target = vis(el) ? el : (el.closest('label') || el.parentElement);
        if (target && vis(target)) return center(target);
      }
      return null;
    },
    captcha() {
      return [...document.querySelectorAll('iframe')].some(f => /hcaptcha|turnstile|recaptcha|challenge/i.test(f.src || '') && vis(f) && f.getBoundingClientRect().width > 80);
    },
    loggedOut() {
      if (/sign-?in|login/i.test(location.pathname)) return true;
      return !![...document.querySelectorAll('button,a')].find(el => vis(el) && /^(sign in|log in|đăng nhập)$/i.test(txt(el)));
    },
    notices() {
      const els = [...document.querySelectorAll('[role=alert],[role=status],[data-sonner-toast],.Toastify__toast,[class*=toast]'), ...dialogs()];
      return els.filter(vis).map(el => txt(el).slice(0, 300)).join(' | ');
    },
    snapshot() {
      return { url: location.href, dialogs: dialogs().map(d => txt(d).slice(0, 400)),
        buttons: [...document.querySelectorAll(CLICKABLE)].filter(vis).map(el => txt(el).slice(0, 50)).filter(Boolean).slice(0, 150),
        fileInputs: [...document.querySelectorAll('input[type=file]')].map(el => el.accept || '(any)'), notices: this.notices() };
    }
  };
  return true;
})()
"""
    }
}
