package ru.strazia.app

import android.annotation.SuppressLint
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentValues
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.util.Base64
import android.webkit.JavascriptInterface
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import android.content.pm.PackageManager
import java.security.MessageDigest
import android.app.AlertDialog
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.webkit.WebViewAssetLoader
import java.io.ByteArrayOutputStream
import kotlin.math.max

/**
 * Стразия (Strazia): оболочка Android вокруг редактора схем (assets/index.html).
 * © 2026 Стразия. Все права защищены. Копирование и распространение без разрешения запрещены.
 * Вся обработка фото идёт на телефоне, в сеть ничего не отправляется.
 */
class MainActivity : ComponentActivity() {

    private lateinit var web: WebView
    private var fileCallback: ValueCallback<Array<Uri>>? = null
    private var pageReady = false
    private var pendingShared: Uri? = null
    @Volatile private var lastSaved: Pair<Uri, String>? = null
    private val recent = java.util.Collections.synchronizedList(mutableListOf<Pair<Uri, String>>())

    private val pickImage =
        registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
            fileCallback?.onReceiveValue(uri?.let { arrayOf(it) })
            fileCallback = null
        }

    private val assetLoader by lazy {
        WebViewAssetLoader.Builder()
            .addPathHandler("/assets/", WebViewAssetLoader.AssetsPathHandler(this))
            .build()
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        if (!isOfficialBuild()) {
            AlertDialog.Builder(this)
                .setTitle("Неофициальная копия")
                .setMessage("Это приложение изменено без разрешения правообладателя. Установите «Стразию» из официального источника.\n\n© 2026 Стразия. Все права защищены.")
                .setCancelable(false)
                .setPositiveButton("Закрыть") { _, _ -> finish() }
                .show()
            return
        }

        web = WebView(this)
        setContentView(web)

        // Отступы под статус-бар, навигацию и клавиатуру (Android 15 рисует edge-to-edge)
        ViewCompat.setOnApplyWindowInsetsListener(web) { v, insets ->
            val b = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or
                    WindowInsetsCompat.Type.displayCutout() or
                    WindowInsetsCompat.Type.ime()
            )
            v.setPadding(b.left, b.top, b.right, b.bottom)
            WindowInsetsCompat.CONSUMED
        }

        with(web.settings) {
            javaScriptEnabled = true
            domStorageEnabled = true      // автосохранение схемы (localStorage)
            allowFileAccess = false
            allowContentAccess = true
            mediaPlaybackRequiresUserGesture = true
            textZoom = 100                // крупный системный шрифт не ломает вёрстку
        }
        web.addJavascriptInterface(Bridge(), "AndroidBridge")

        web.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(
                view: WebView,
                request: WebResourceRequest
            ): WebResourceResponse? = assetLoader.shouldInterceptRequest(request.url)

            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                val url = request.url
                if (url.host == WebViewAssetLoader.DEFAULT_DOMAIN) return false
                // Внешние ссылки открываем в браузере
                try {
                    startActivity(Intent(Intent.ACTION_VIEW, url))
                } catch (_: ActivityNotFoundException) {
                }
                return true
            }

            override fun onPageFinished(view: WebView, url: String) {
                pageReady = true
                pendingShared?.let { openSharedImage(it) }
                pendingShared = null
            }
        }

        web.webChromeClient = object : WebChromeClient() {
            override fun onShowFileChooser(
                webView: WebView,
                filePathCallback: ValueCallback<Array<Uri>>,
                fileChooserParams: FileChooserParams
            ): Boolean {
                fileCallback?.onReceiveValue(null)
                fileCallback = filePathCallback
                // Фото — из галереи, таблица поставщика (CSV) — любой файл
                val types = fileChooserParams.acceptTypes.filter { it.isNotBlank() }
                val mime = if (types.isEmpty() || types.any { it.startsWith("image") }) "image/*" else "*/*"
                return try {
                    pickImage.launch(mime)
                    true
                } catch (_: ActivityNotFoundException) {
                    fileCallback = null
                    false
                }
            }
        }

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                // Сначала закрываем открытую панель на странице, иначе выходим
                web.evaluateJavascript("window.androidBack ? window.androidBack() : false") { r ->
                    if (r != "true") {
                        isEnabled = false
                        onBackPressedDispatcher.onBackPressed()
                        isEnabled = true
                    }
                }
            }
        })

        if (savedInstanceState != null) {
            web.restoreState(savedInstanceState)
        }
        if (web.url == null) {
            web.loadUrl("https://${WebViewAssetLoader.DEFAULT_DOMAIN}/assets/index.html")
        }
        handleIntent(intent)
    }

    /** Подпись APK должна совпадать с официальным ключом (SHA-256 сертификата). */
    private fun isOfficialBuild(): Boolean = try {
        val info = packageManager.getPackageInfo(packageName, PackageManager.GET_SIGNING_CERTIFICATES)
        val signers = info.signingInfo?.apkContentsSigners ?: emptyArray()
        signers.any { sig ->
            MessageDigest.getInstance("SHA-256").digest(sig.toByteArray())
                .joinToString("") { "%02x".format(it) } == OFFICIAL_CERT_SHA256
        }
    } catch (e: Exception) {
        false
    }

    companion object {
        private const val OFFICIAL_CERT_SHA256 =
            "ec3fe647178172dc6818f4b0f41967e605ac77a9f2a79dbd43d3e2131bba8c30"
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (::web.isInitialized) handleIntent(intent)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        if (::web.isInitialized) web.saveState(outState)
    }

    override fun onDestroy() {
        if (::web.isInitialized) web.destroy()
        super.onDestroy()
    }

    /** Фото, присланное через «Поделиться» из галереи. */
    private fun handleIntent(intent: Intent?) {
        if (intent?.action != Intent.ACTION_SEND) return
        @Suppress("DEPRECATION")
        val uri = intent.getParcelableExtra<Uri>(Intent.EXTRA_STREAM) ?: return
        if (pageReady) openSharedImage(uri) else pendingShared = uri
    }

    private fun openSharedImage(uri: Uri) {
        Thread {
            val dataUrl = try {
                // Уменьшаем до 1200 px по длинной стороне, как и в веб-версии
                val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) }
                var sample = 1
                while (max(opts.outWidth, opts.outHeight) / (sample * 2) >= 1200) sample *= 2
                val bmp = contentResolver.openInputStream(uri)?.use {
                    BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample })
                } ?: return@Thread
                val out = ByteArrayOutputStream()
                bmp.compress(Bitmap.CompressFormat.JPEG, 88, out)
                "data:image/jpeg;base64," + Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
            } catch (e: Exception) {
                runOnUiThread { Toast.makeText(this, "Не удалось открыть фото", Toast.LENGTH_SHORT).show() }
                return@Thread
            }
            runOnUiThread {
                web.evaluateJavascript("window.androidOpenImage && window.androidOpenImage('$dataUrl')", null)
            }
        }.start()
    }

    /** Методы, доступные из JavaScript как window.AndroidBridge. */
    inner class Bridge {

        /** Сохраняет файл в «Загрузки/Strazia». Возвращает "ok" или текст ошибки. */
        @JavascriptInterface
        fun save(name: String, mime: String, base64: String): String {
            return try {
                val bytes = Base64.decode(base64, Base64.DEFAULT)
                val values = ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, name)
                    put(MediaStore.Downloads.MIME_TYPE, mime)
                    put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/Strazia")
                    put(MediaStore.Downloads.IS_PENDING, 1)
                }
                val resolver = contentResolver
                val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                    ?: return "Не удалось создать файл"
                resolver.openOutputStream(uri)?.use { it.write(bytes) }
                    ?: return "Не удалось записать файл"
                values.clear()
                values.put(MediaStore.Downloads.IS_PENDING, 0)
                resolver.update(uri, values, null, null)
                lastSaved = uri to mime
                recent.add(uri to mime)
                while (recent.size > 8) recent.removeAt(0)
                "ok"
            } catch (e: Exception) {
                "Ошибка сохранения: ${e.message}"
            }
        }

        /** Открывает системное «Поделиться» для последнего сохранённого файла. */
        @JavascriptInterface
        fun shareLast() {
            val (uri, mime) = lastSaved ?: return
            runOnUiThread {
                val send = Intent(Intent.ACTION_SEND).apply {
                    type = mime
                    putExtra(Intent.EXTRA_STREAM, uri)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                try {
                    startActivity(Intent.createChooser(send, "Поделиться схемой"))
                } catch (_: ActivityNotFoundException) {
                    Toast.makeText(this@MainActivity, "Нет приложений для отправки", Toast.LENGTH_SHORT).show()
                }
            }
        }

        /** Открывает последний сохранённый файл в подходящей программе (PDF-просмотрщик, галерея, Excel). */
        @JavascriptInterface
        fun openLast() {
            val (uri, mime) = lastSaved ?: return
            runOnUiThread {
                val view = Intent(Intent.ACTION_VIEW).apply {
                    setDataAndType(uri, mime)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                try {
                    startActivity(Intent.createChooser(view, "Открыть файл"))
                } catch (_: ActivityNotFoundException) {
                    Toast.makeText(this@MainActivity, "Нет программы, чтобы открыть этот файл", Toast.LENGTH_SHORT).show()
                }
            }
        }

        /** Отправляет несколько последних сохранённых файлов одним письмом (выбор почты в «Поделиться»). */
        @JavascriptInterface
        fun shareRecent(count: Int, subject: String) {
            val list = recent.takeLast(count.coerceIn(1, 8))
            if (list.isEmpty()) return
            runOnUiThread {
                val send = Intent(Intent.ACTION_SEND_MULTIPLE).apply {
                    type = "*/*"
                    putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(list.map { it.first }))
                    putExtra(Intent.EXTRA_SUBJECT, subject)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                try {
                    startActivity(Intent.createChooser(send, "Отправить на почту"))
                } catch (_: ActivityNotFoundException) {
                    Toast.makeText(this@MainActivity, "Нет почтовой программы", Toast.LENGTH_SHORT).show()
                }
            }
        }

        @JavascriptInterface
        fun copy(text: String) {
            runOnUiThread {
                val cm = getSystemService(ClipboardManager::class.java)
                cm.setPrimaryClip(ClipData.newPlainText("Стразия", text))
            }
        }

        /** Реальная плотность экрана (точек на дюйм) — для показа схемы в натуральную величину. */
        /** Открывает фото, которое не понимает WebView (HEIC/HEIF с iPhone и др.), и отдаёт JPEG (base64) или "ERR …". */
        @JavascriptInterface
        fun decodeImage(base64: String): String = try {
            val bytes = Base64.decode(base64, Base64.DEFAULT)
            val bmp = ImageDecoder.decodeBitmap(ImageDecoder.createSource(java.nio.ByteBuffer.wrap(bytes))) { d, info, _ ->
                d.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                val m = max(info.size.width, info.size.height)
                if (m > 2400) {
                    val k = 2400f / m
                    d.setTargetSize(max(1, (info.size.width * k).toInt()), max(1, (info.size.height * k).toInt()))
                }
            }
            val out = ByteArrayOutputStream()
            bmp.compress(Bitmap.CompressFormat.JPEG, 92, out)
            Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
        } catch (e: Throwable) {
            "ERR " + (e.message ?: e.javaClass.simpleName)
        }

        @JavascriptInterface
        fun dpi(): Float = resources.displayMetrics.xdpi

        @JavascriptInterface
        fun version(): String = packageManager.getPackageInfo(packageName, 0).versionName ?: ""
    }
}
