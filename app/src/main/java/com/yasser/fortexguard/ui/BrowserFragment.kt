package com.yasser.fortexguard.ui

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.TextView
import android.widget.Toast
import androidx.fragment.app.Fragment
import com.google.android.material.button.MaterialButton
import com.yasser.fortexguard.R
import com.yasser.fortexguard.data.AppPrefs
import com.yasser.fortexguard.data.GuardDatabase
import com.yasser.fortexguard.data.ModemApiClient
import com.yasser.fortexguard.engine.AccuracyEngine
import com.yasser.fortexguard.model.MonitorMode
import com.yasser.fortexguard.service.MonitorService

class BrowserFragment : Fragment(), RefreshableTab {

    private lateinit var appContext: Context
    private lateinit var prefs: AppPrefs
    private lateinit var db: GuardDatabase
    private lateinit var engine: AccuracyEngine

    private lateinit var webView: WebView
    private lateinit var tvHotspotNotice: TextView
    private lateinit var btnReload: MaterialButton
    private lateinit var btnReadTable: MaterialButton
    private lateinit var btnAutoRead: MaterialButton

    private val handler = Handler(Looper.getMainLooper())
    private var lastXhrCaptureMs = 0L
    private var hasLoadedOnce = false

    private val autoReadRunnable = object : Runnable {
        override fun run() {
            if (isAdded && prefs.browserAutoRead && prefs.monitorMode == MonitorMode.MODEM) {
                triggerManualFetchInWebView()
                handler.postDelayed(this, prefs.checkIntervalSec * 1000L)
            }
        }
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View = inflater.inflate(R.layout.fragment_browser, container, false)

    @SuppressLint("SetJavaScriptEnabled")
    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        appContext = requireContext().applicationContext
        prefs = AppPrefs(appContext)
        db = GuardDatabase(appContext)
        engine = AccuracyEngine(appContext, db, prefs)

        webView = view.findViewById(R.id.webView)
        tvHotspotNotice = view.findViewById(R.id.tvHotspotNotice)
        btnReload = view.findViewById(R.id.btnReload)
        btnReadTable = view.findViewById(R.id.btnReadTable)
        btnAutoRead = view.findViewById(R.id.btnAutoRead)

        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(webView, true)

        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            useWideViewPort = true
            loadWithOverviewMode = true
        }

        webView.addJavascriptInterface(SnifferBridge(), "FortexBridge")
        webView.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                return false
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                syncCookiesFromWebView(url)
                injectXhrSniffer()
            }
        }

        btnReload.setOnClickListener {
            hasLoadedOnce = true
            webView.loadUrl(prefs.routerBaseUrl)
        }

        btnReadTable.setOnClickListener {
            lastXhrCaptureMs = 0L
            triggerManualFetchInWebView()
            Toast.makeText(requireContext(), "جاري قراءة جدول المودم...", Toast.LENGTH_SHORT).show()
        }

        btnAutoRead.setOnClickListener {
            prefs.browserAutoRead = !prefs.browserAutoRead
            updateAutoReadUi()
        }

        updateModeBanner()
        updateAutoReadUi()
        // Lazy-load WebView only when the user actually switches to this tab in Modem Mode
    }

    override fun onTabSelectedRefresh() {
        if (!isAdded) return
        updateModeBanner()
        updateAutoReadUi()
        if (!hasLoadedOnce && prefs.monitorMode == MonitorMode.MODEM) {
            hasLoadedOnce = true
            webView.loadUrl(prefs.routerBaseUrl)
        }
    }

    override fun onDestroyView() {
        handler.removeCallbacks(autoReadRunnable)
        super.onDestroyView()
    }

    private fun updateModeBanner() {
        tvHotspotNotice.visibility =
            if (prefs.monitorMode == MonitorMode.HOTSPOT) View.VISIBLE else View.GONE
    }

    private fun updateAutoReadUi() {
        handler.removeCallbacks(autoReadRunnable)
        if (prefs.browserAutoRead) {
            btnAutoRead.text = "تلقائي: نشط"
            if (prefs.monitorMode == MonitorMode.MODEM) {
                handler.postDelayed(autoReadRunnable, prefs.checkIntervalSec * 1000L)
            }
        } else {
            btnAutoRead.text = "تلقائي: إيقاف"
        }
    }

    private fun syncCookiesFromWebView(url: String?) {
        val target = url ?: prefs.routerBaseUrl
        val cookie = CookieManager.getInstance().getCookie(target)
        if (!cookie.isNullOrBlank()) {
            prefs.savedCookie = cookie
        }
    }

    private fun injectXhrSniffer() {
        val js = """
            (function() {
                if (window.__fortexHooked) return;
                window.__fortexHooked = true;
                var origOpen = XMLHttpRequest.prototype.open;
                var origSend = XMLHttpRequest.prototype.send;
                XMLHttpRequest.prototype.open = function(method, url) {
                    this.__fortexUrl = url || '';
                    return origOpen.apply(this, arguments);
                };
                XMLHttpRequest.prototype.send = function() {
                    this.addEventListener('load', function() {
                        try {
                            if (this.__fortexUrl && this.__fortexUrl.indexOf('get_user_data_limit_list') !== -1) {
                                FortexBridge.onXhrResponse(this.__fortexUrl, this.responseText || '');
                            }
                        } catch (e) {}
                    });
                    return origSend.apply(this, arguments);
                };
            })();
        """.trimIndent()
        webView.evaluateJavascript(js, null)
    }

    private fun triggerManualFetchInWebView() {
        val apiPath = "/api.cgi?path=statistics&method=get_user_data_limit_list&timeout=20&_=" + System.currentTimeMillis()
        val js = """
            (function() {
                fetch('$apiPath', { credentials: 'include' })
                  .then(function(r) { return r.text(); })
                  .then(function(t) { FortexBridge.onXhrResponse('$apiPath', t); })
                  .catch(function(e) {});
            })();
        """.trimIndent()
        webView.evaluateJavascript(js, null)
    }

    inner class SnifferBridge {
        @JavascriptInterface
        fun onXhrResponse(url: String, body: String) {
            if (prefs.monitorMode != MonitorMode.MODEM) return
            val now = System.currentTimeMillis()
            val minGapMs = prefs.checkIntervalSec * 1000L
            if (prefs.throttleBrowserCapture && lastXhrCaptureMs > 0L && (now - lastXhrCaptureMs) < minGapMs) {
                return
            }
            val readings = ModemApiClient.parseUserDataLimitJson(body)
            if (readings.isNotEmpty()) {
                lastXhrCaptureMs = now
                syncCookiesFromWebView(prefs.routerBaseUrl)
                engine.processReadings(readings, MonitorMode.MODEM, "XHR")
                val intent = Intent(MonitorService.ACTION_DATA_UPDATED).setPackage(appContext.packageName)
                appContext.sendBroadcast(intent)
            }
        }
    }
}
