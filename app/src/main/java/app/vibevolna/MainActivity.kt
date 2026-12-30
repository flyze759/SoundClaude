package app.vibevolna

import android.content.ComponentName
import android.content.pm.PackageManager
import android.content.ClipData
import android.content.ContentValues
import android.os.Build
import android.provider.MediaStore
import android.widget.Toast
import androidx.core.content.FileProvider
import java.io.File
import java.io.IOException
import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.webkit.*
import android.widget.FrameLayout
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.webkit.WebViewAssetLoader
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import org.json.JSONObject

class MainActivity : AppCompatActivity() {
    private val THEMES = listOf("orange", "violet", "green", "white")
    private lateinit var web: WebView
    private var pending: ValueCallback<Array<Uri>>? = null

    private val picker = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val clip = result.data?.clipData
        val uris: Array<Uri>? = when {
            result.resultCode != Activity.RESULT_OK -> null
            clip != null -> Array(clip.itemCount) { clip.getItemAt(it).uri }
            else -> result.data?.data?.let { arrayOf(it) }
        }
        pending?.onReceiveValue(uris)
        pending = null
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        web = WebView(this)
        web.setRendererPriorityPolicy(WebView.RENDERER_PRIORITY_IMPORTANT, false)
        val root = FrameLayout(this).apply { addView(web) }
        setContentView(root)

        // Отступы под строку состояния, вырез камеры и клавиатуру
        WindowCompat.setDecorFitsSystemWindows(window, false)
        ViewCompat.setOnApplyWindowInsetsListener(root) { view, insets ->
            val i = insets.getInsets(WindowInsetsCompat.Type.statusBars() or
                    WindowInsetsCompat.Type.displayCutout() or WindowInsetsCompat.Type.ime())
            view.setPadding(i.left, i.top, i.right, i.bottom)
            WindowInsetsCompat.CONSUMED
        }
        hideBars()

        // Файлы из assets отдаются по https, чтобы работали плеер SoundCloud и localStorage
        val assets = WebViewAssetLoader.Builder()
            .addPathHandler("/assets/", WebViewAssetLoader.AssetsPathHandler(this))
            .build()
        web.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            mediaPlaybackRequiresUserGesture = false
        }
        web.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest) =
                assets.shouldInterceptRequest(request.url)

            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                if (!request.isForMainFrame || request.url.host == "appassets.androidplatform.net") return false
                try {
                    startActivity(Intent(Intent.ACTION_VIEW, request.url))
                } catch (_: ActivityNotFoundException) {
                }
                return true
            }
        }
        web.webChromeClient = object : WebChromeClient() {
            override fun onShowFileChooser(
                view: WebView,
                callback: ValueCallback<Array<Uri>>,
                params: FileChooserParams
            ): Boolean {
                pending?.onReceiveValue(null)
                pending = callback
                return try {
                    picker.launch(params.createIntent().putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true))
                    true
                } catch (_: ActivityNotFoundException) {
                    pending = null
                    false
                }
            }
        }
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                moveTaskToBack(true)
            }
        })
        // Сообщения принимаются только от главной страницы: превью и SoundCloud доступа не имеют
        if (WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) {
            WebViewCompat.addWebMessageListener(
                web, "vvNative", setOf("https://appassets.androidplatform.net")
            ) { _, message, _, isMainFrame, _ ->
                val data = message.data
                if (isMainFrame && data != null) onPlayer(data)
            }
        }
        PlayerService.control = { action ->
            web.post { web.evaluateJavascript("window.vvControl&&vvControl('$action')", null) }
        }
        web.loadUrl("https://appassets.androidplatform.net/assets/index.html")
    }

    /** Сохраняет проект в «Загрузки» или отдаёт его в другое приложение. */
    private fun export(type: String, rawName: String, code: String) {
        val name = rawName.replace(Regex("[\\\\/:*?\"<>|]"), " ").ifBlank { "soundclaude.html" }
        try {
            if (type == "share") {
                val dir = File(cacheDir, "share").apply { mkdirs() }
                val file = File(dir, name).apply { writeText(code) }
                val uri = FileProvider.getUriForFile(this, "$packageName.files", file)
                val send = Intent(Intent.ACTION_SEND)
                    .setType("text/html")
                    .putExtra(Intent.EXTRA_STREAM, uri)
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                send.clipData = ClipData.newRawUri(name, uri)
                startActivity(Intent.createChooser(send, "Отправить проект"))
            } else if (Build.VERSION.SDK_INT >= 29) {
                val values = ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, name)
                    put(MediaStore.Downloads.MIME_TYPE, "text/html")
                }
                val uri = contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                    ?: throw IOException()
                contentResolver.openOutputStream(uri)?.use { it.write(code.toByteArray()) }
                    ?: throw IOException()
                toast("Сохранено в «Загрузки»: $name")
            } else {
                toast("На этой версии Android используйте «Поделиться»")
            }
        } catch (_: Exception) {
            toast("Не получилось сохранить файл")
        }
    }

    private fun artFor(theme: String) = when (theme) {
        "violet" -> R.drawable.ic_fg_violet
        "green" -> R.drawable.ic_fg_green
        "white" -> R.drawable.ic_fg_white
        else -> R.drawable.ic_fg
    }

    /** Значок на рабочем столе меняем при сворачивании, чтобы не мешать работе. */
    private fun applyIcon() {
        val chosen = getPreferences(MODE_PRIVATE).getString("theme", "orange") ?: "orange"
        // сначала включаем новый, потом выключаем остальные, чтобы значок не пропадал
        for (name in listOf(chosen) + THEMES.filter { it != chosen }) {
            val component = ComponentName(this, "app.vibevolna.Icon_$name")
            val state = if (name == chosen) PackageManager.COMPONENT_ENABLED_STATE_ENABLED
            else PackageManager.COMPONENT_ENABLED_STATE_DISABLED
            // лишний вызов заставил бы лаунчер перечитывать значки
            if (packageManager.getComponentEnabledSetting(component) != state) {
                packageManager.setComponentEnabledSetting(component, state, PackageManager.DONT_KILL_APP)
            }
        }
    }

    private fun toast(text: String) = Toast.makeText(this, text, Toast.LENGTH_LONG).show()

    private fun onPlayer(data: String) {
        val state = JSONObject(data)
        if (state.optString("type") == "theme") {
            val name = state.optString("name")
            if (name in THEMES) {
                getPreferences(MODE_PRIVATE).edit().putString("theme", name).apply()
                PlayerService.defaultArt = artFor(name)
            }
            return
        }
        if (state.has("type")) {
            export(state.optString("type"), state.optString("name"), state.optString("code"))
            return
        }
        PlayerService.title = state.optString("title")
        PlayerService.playing = state.optBoolean("playing")
        PlayerService.position = state.optLong("position")
        PlayerService.duration = state.optLong("duration")
        PlayerService.art = state.optString("art")
        val service = PlayerService.instance
        if (service != null) {
            service.refresh()
        } else if (PlayerService.playing) {
            try {
                startForegroundService(Intent(this, PlayerService::class.java))
            } catch (_: IllegalStateException) {
                // из фона Android может не разрешить запуск службы
            }
        }
    }

    // в фоне волну не рисуем
    override fun onStart() {
        super.onStart()
        web.evaluateJavascript("window.vvHidden=false", null)
    }

    override fun onStop() {
        web.evaluateJavascript("window.vvHidden=true", null)
        applyIcon()
        super.onStop()
    }

    override fun onDestroy() {
        PlayerService.control = null
        PlayerService.playing = false
        stopService(Intent(this, PlayerService::class.java))
        web.destroy()
        super.onDestroy()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) hideBars()
    }

    private fun hideBars() {
        WindowInsetsControllerCompat(window, window.decorView).apply {
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            // строка состояния видна, нижняя навигация по-прежнему скрыта
            hide(WindowInsetsCompat.Type.navigationBars())
            show(WindowInsetsCompat.Type.statusBars())
            isAppearanceLightStatusBars = false
        }
    }
}
