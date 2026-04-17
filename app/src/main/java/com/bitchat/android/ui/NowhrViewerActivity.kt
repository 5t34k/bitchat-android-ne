package com.bitchat.android.ui

import android.annotation.SuppressLint
import android.os.Bundle
import android.util.Log
import android.view.ViewGroup
import android.webkit.ConsoleMessage
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.updateLayoutParams
import androidx.webkit.WebViewAssetLoader

/**
 * Displays Nowhere content by loading the bundled renderer with the URL fragment.
 * Uses WebViewAssetLoader to serve assets via https:// so ES modules work (CORS requires a real origin).
 * No network request is made — the renderer and content are both local.
 */
class NowhrViewerActivity : OrientationAwareActivity() {

    companion object {
        const val EXTRA_FRAGMENT = "fragment"
        private const val ASSET_BASE = "https://appassets.androidplatform.net/assets/nowhere/"

        /**
         * Bootstrap page that runs once before navigating to s.html.
         *
         * Earlier builds of the bundled Nowhere renderer registered a service worker
         * with a cache-first strategy. Android WebView preserves service worker state
         * across APK reinstalls, so a previously-installed SW would keep serving stale
         * JS bundles after we ship a new Nowhere build — breaking v2 link decoding.
         *
         * Running at the asset origin, this page clears the CacheStorage (which the
         * SW reads) and unregisters any lingering SWs, then forwards to s.html with
         * the original fragment intact. New builds no longer register an SW at all,
         * but this shim keeps existing installs recoverable.
         */
        private fun bootstrapHtml(fragment: String): String {
            val escaped = fragment
                .replace("\\", "\\\\")
                .replace("\"", "\\\"")
                .replace("\n", "\\n")
                .replace("\r", "\\r")
                .replace("<", "\\u003c")
            return """
<!DOCTYPE html>
<html><head><meta charset="utf-8"></head><body><script>
(async function(){
  try {
    if ('caches' in self) {
      const keys = await caches.keys();
      await Promise.all(keys.map(k => caches.delete(k)));
    }
  } catch(e) {}
  try {
    if ('serviceWorker' in navigator) {
      const regs = await navigator.serviceWorker.getRegistrations();
      await Promise.all(regs.map(r => r.unregister()));
    }
  } catch(e) {}
  location.replace('${ASSET_BASE}s.html#' + "$escaped");
})();
</script></body></html>
            """.trimIndent()
        }
    }

    @OptIn(ExperimentalMaterial3Api::class)
    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val fragment = intent.getStringExtra(EXTRA_FRAGMENT) ?: run {
            finish()
            return
        }

        // Debug: check what's actually in the APK assets
        try {
            val topLevel = assets.list("nowhere") ?: emptyArray()
            Log.d("NowhrViewer", "assets/nowhere/ contains: ${topLevel.joinToString()}")
            val appDir = assets.list("nowhere/_app") ?: emptyArray()
            Log.d("NowhrViewer", "assets/nowhere/_app/ contains: ${appDir.joinToString()}")
            val immDir = assets.list("nowhere/_app/immutable") ?: emptyArray()
            Log.d("NowhrViewer", "assets/nowhere/_app/immutable/ contains: ${immDir.joinToString()}")
            val entryDir = assets.list("nowhere/_app/immutable/entry") ?: emptyArray()
            Log.d("NowhrViewer", "assets/nowhere/_app/immutable/entry/ contains: ${entryDir.joinToString()}")
        } catch (e: Exception) {
            Log.e("NowhrViewer", "Asset listing failed", e)
        }

        // Serves app/src/main/assets/ at https://appassets.androidplatform.net/assets/
        val assetLoader = WebViewAssetLoader.Builder()
            .addPathHandler("/assets/", WebViewAssetLoader.AssetsPathHandler(this))
            .build()

        setContent {
            MaterialTheme {
                Scaffold(
                    topBar = {
                        TopAppBar(
                            title = { Text("Nowhere") },
                            navigationIcon = {
                                IconButton(onClick = { finish() }) {
                                    Icon(
                                        imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                                        contentDescription = "Back"
                                    )
                                }
                            }
                        )
                    }
                ) { padding ->
                    AndroidView(
                        factory = { context ->
                            WebView(context).apply {
                                WebView.setWebContentsDebuggingEnabled(true)
                                settings.javaScriptEnabled = true
                                settings.domStorageEnabled = true
                                settings.cacheMode = WebSettings.LOAD_NO_CACHE
                                settings.allowFileAccess = true
                                settings.allowContentAccess = true
                                webChromeClient = object : WebChromeClient() {
                                    override fun onConsoleMessage(msg: ConsoleMessage?): Boolean {
                                        msg?.let {
                                            Log.d("NowhrViewer", "${it.messageLevel()}: ${it.message()} [${it.sourceId()}:${it.lineNumber()}]")
                                        }
                                        return true
                                    }
                                }
                                webViewClient = object : WebViewClient() {
                                    override fun shouldInterceptRequest(
                                        view: WebView?,
                                        request: WebResourceRequest?
                                    ): WebResourceResponse? {
                                        val response = request?.let { assetLoader.shouldInterceptRequest(it.url) }
                                        // ES modules require correct MIME type
                                        if (response != null && request?.url?.path?.endsWith(".js") == true) {
                                            response.mimeType = "application/javascript"
                                        }
                                        if (response != null && request?.url?.path?.endsWith(".css") == true) {
                                            response.mimeType = "text/css"
                                        }
                                        Log.d("NowhrViewer", "REQ: ${request?.url} -> ${if (response != null) "OK (${response.mimeType})" else "null"}")
                                        return response
                                    }

                                    override fun shouldOverrideUrlLoading(
                                        view: WebView?,
                                        request: WebResourceRequest?
                                    ): Boolean {
                                        val url = request?.url?.toString() ?: return false
                                        // Allow navigation within the local renderer
                                        if (url.startsWith("https://appassets.androidplatform.net/")) {
                                            return false
                                        }
                                        // Block external navigation
                                        return true
                                    }
                                }

                                loadDataWithBaseURL(
                                    ASSET_BASE,
                                    bootstrapHtml(fragment),
                                    "text/html",
                                    "UTF-8",
                                    null
                                )
                            }
                        },
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(padding),
                        update = { webView ->
                            webView.updateLayoutParams<ViewGroup.LayoutParams> {
                                width = ViewGroup.LayoutParams.MATCH_PARENT
                                height = ViewGroup.LayoutParams.MATCH_PARENT
                            }
                        },
                        onRelease = { webView ->
                            try { webView.stopLoading() } catch (_: Throwable) {}
                            try { webView.clearHistory() } catch (_: Throwable) {}
                            try { webView.loadUrl("about:blank") } catch (_: Throwable) {}
                            try { webView.removeAllViews() } catch (_: Throwable) {}
                            try { webView.destroy() } catch (_: Throwable) {}
                        }
                    )
                }
            }
        }
    }
}
