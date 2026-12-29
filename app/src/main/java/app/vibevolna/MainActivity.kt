package app.vibevolna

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

/** Пока играет музыка, страница не должна считать себя свёрнутой. */
class BackgroundWebView(context: Context) : WebView(context) {
    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(if (PlayerService.playing) View.VISIBLE else visibility)
    }
}

class MainActivity : AppCompatActivity() {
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
        web = BackgroundWebView(this)
        web.setRendererPriorityPolicy(WebView.RENDERER_PRIORITY_IMPORTANT, false)
        val root = FrameLayout(this).apply { addView(web) }
        setContentView(root)

        // Отступы только под вырез камеры и клавиатуру
        WindowCompat.setDecorFitsSystemWindows(window, false)
        ViewCompat.setOnApplyWindowInsetsListener(root) { view, insets ->
            val i = insets.getInsets(WindowInsetsCompat.Type.displayCutout() or WindowInsetsCompat.Type.ime())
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

    private fun onPlayer(data: String) {
        val state = JSONObject(data)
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
            hide(WindowInsetsCompat.Type.systemBars())
        }
    }
}
