package app.useinline

import android.annotation.SuppressLint
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowInsets
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import org.json.JSONObject

/**
 * Shows the waiting room's page. It is see-through until the page says that there is a line, so someone who
 * can go straight on only sees a spinner, and only when that takes a moment.
 */
internal class InlineActivity : Activity() {
    private val main = Handler(Looper.getMainLooper())
    private var room: InlineRoom? = null
    private lateinit var root: FrameLayout
    private lateinit var column: LinearLayout
    private lateinit var spinner: ProgressBar
    private var web: WebView? = null
    private var shown = false
    private val giveUp = Runnable { settle { unavailable() } }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        room = InlineRoom.open[intent.getStringExtra(ROOM)]
        // Android stopped the app in the meantime, so nobody is waiting for the answer any more. The place is kept.
        if (room == null) return finish()

        root = FrameLayout(this)
        spinner = ProgressBar(this).apply { visibility = View.INVISIBLE }
        column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            alpha = 0f
        }
        column.addView(closeButton(), LinearLayout.LayoutParams(dp(56), dp(48), 0f).apply { gravity = Gravity.END })
        root.addView(column, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        root.addView(spinner, FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.CENTER))
        root.setOnApplyWindowInsetsListener { view, insets -> insets.also { keepClear(view, it) } }
        setContentView(root)
        load()
        main.postDelayed({ if (!shown) spinner.visibility = View.VISIBLE }, 500)
        main.postDelayed(giveUp, PATIENCE)
    }

    private fun closeButton() = Button(this, null, android.R.attr.borderlessButtonStyle).apply {
        text = "✕"
        textSize = 18f
        setTextColor(Color.BLACK)
        contentDescription = getString(R.string.inline_close)
        setOnClickListener { finish() }
    }

    /** Keeps the page out from under the system bars, the camera and the keyboard. */
    @Suppress("DEPRECATION")
    private fun keepClear(view: View, insets: WindowInsets) {
        if (Build.VERSION.SDK_INT >= 30) {
            val i = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout() or WindowInsets.Type.ime())
            view.setPadding(i.left, i.top, i.right, i.bottom)
        } else {
            view.setPadding(insets.systemWindowInsetLeft, insets.systemWindowInsetTop, insets.systemWindowInsetRight, insets.systemWindowInsetBottom)
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun load() {
        val view = WebView(this)
        view.settings.javaScriptEnabled = true
        view.settings.domStorageEnabled = true
        view.settings.allowFileAccess = false
        view.settings.allowContentAccess = false
        // The check against bots keeps a cookie of its own.
        CookieManager.getInstance().setAcceptThirdPartyCookies(view, true)
        view.addJavascriptInterface(Bridge(), "InlineApp")
        view.webViewClient = Client()
        web = view
        column.addView(view, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
        view.loadUrl("${room!!.address}?app=1")
    }

    private fun show() {
        if (shown) return
        shown = true
        main.removeCallbacks(giveUp)
        // Saved now, so the place survives if Android stops the app while it is in the background.
        CookieManager.getInstance().flush()
        spinner.visibility = View.GONE
        root.setBackgroundColor(Color.WHITE)
        column.animate().alpha(1f).duration = 150
    }

    /** Gives the answer once, and leaves. */
    private fun settle(answer: InlineRoom.() -> Unit) {
        val asked = room ?: return
        room = null
        finish()
        asked.answer()
    }

    override fun onDestroy() {
        super.onDestroy()
        main.removeCallbacksAndMessages(null)
        web?.destroy()
        web = null
        // Every other way out, such as the button or going back: they closed it.
        if (isFinishing) settle { finish(Entry.Closed) }
    }

    /** What the page tells us. The messages are in src/room/app.ts. */
    inner class Bridge {
        @JavascriptInterface
        fun postMessage(text: String) {
            main.post { hear(text) }
        }
    }

    internal fun hear(text: String) {
        val message = runCatching { JSONObject(text) }.getOrNull() ?: return
        when (message.optString("type")) {
            "waiting" -> show()
            "admitted" -> {
                val pass = message.optString("pass")
                if (pass.isNotEmpty()) settle { admitted(pass, message.optLong("seconds")) }
            }
            "open" -> settle { finish(Entry.LetIn(null)) }
            "unavailable" -> settle { unavailable() }
        }
    }

    private inner class Client : WebViewClient() {
        private val home = Uri.parse(room!!.address).authority

        /** Only the waiting room opens here. Any other link opens in the browser. */
        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
            if (request.url.authority == home || !request.isForMainFrame) return false
            if (request.url.scheme in setOf("https", "mailto")) {
                try {
                    startActivity(Intent(Intent.ACTION_VIEW, request.url))
                } catch (_: ActivityNotFoundException) {
                    // No app for it.
                }
            }
            return true
        }

        override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) = failed(request)
        override fun onReceivedHttpError(view: WebView, request: WebResourceRequest, response: WebResourceResponse) = failed(request)

        private fun failed(request: WebResourceRequest) {
            if (!request.isForMainFrame) return
            if (!shown) settle { unavailable() } else main.postDelayed({ web?.loadUrl("${room?.address ?: return@postDelayed}?app=1") }, 3000)
        }

        /** Android may stop the page to save memory. Loading it again gives back the same place. */
        override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
            column.removeView(view)
            view.destroy()
            if (room != null) load()
            return true
        }
    }

    private fun dp(size: Int) = (size * resources.displayMetrics.density).toInt()

    companion object {
        const val ROOM = "room"
        private const val PATIENCE = 10_000L
    }
}
