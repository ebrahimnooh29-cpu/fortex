package com.fortex.guard.ui

import android.annotation.SuppressLint
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.webkit.*
import android.widget.Button
import android.widget.EditText
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.fragment.app.Fragment
import com.fortex.guard.R
import com.fortex.guard.data.GuardDatabase
import com.fortex.guard.engine.AccuracyEngine
import com.fortex.guard.engine.UniversalTrafficParser
import com.fortex.guard.service.MonitorService

class BrowserFragment : Fragment() {

    private lateinit var db: GuardDatabase
    private lateinit var engine: AccuracyEngine
    private lateinit var webView: WebView
    private lateinit var etUrl: EditText
    private lateinit var btnCapturedApis: Button
    private lateinit var btnAutoBrowserWatch: Button

    private val discoveredEndpoints = LinkedHashSet<String>()
    private val autoHandler = Handler(Looper.getMainLooper())
    private var autoWatchActive = false

    private val autoWatchRunnable = object : Runnable {
        override fun run() {
            if (!autoWatchActive || !isAdded) return
            scrapeCurrentPageDom(silent = true)
            val delayMs = db.getConfig().intervalSec.coerceAtLeast(8) * 1000L
            autoHandler.postDelayed(this, delayMs)
        }
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        return inflater.inflate(R.layout.fragment_browser, container, false)
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        db = GuardDatabase(requireContext())
        engine = AccuracyEngine(db)

        webView = view.findViewById(R.id.modemWebView)
        etUrl = view.findViewById(R.id.etBrowserUrl)
        btnCapturedApis = view.findViewById(R.id.btnCapturedApis)
        btnAutoBrowserWatch = view.findViewById(R.id.btnAutoBrowserWatch)

        val baseUrl = db.getConfig().baseUrl
        etUrl.setText(baseUrl)

        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(webView, true)

        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            useWideViewPort = true
            loadWithOverviewMode = true
            builtInZoomControls = true
            displayZoomControls = false
            mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
        }

        webView.addJavascriptInterface(SnifferBridge(), "FortexSniffer")

        webView.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(view: WebView?, request: WebResourceRequest?): WebResourceResponse? {
                val url = request?.url?.toString() ?: return super.shouldInterceptRequest(view, request)
                val lower = url.lowercase()
                if ((lower.contains("/api/") || lower.contains("goform") || lower.contains("reqproc") ||
                            lower.contains("host") || lower.contains("client") || lower.contains("station") ||
                            lower.contains("traffic") || lower.contains("stat") || lower.endsWith(".json") ||
                            lower.endsWith(".xml")) && !lower.endsWith(".js") && !lower.endsWith(".css") && !lower.endsWith(".png")
                ) {
                    synchronized(discoveredEndpoints) {
                        discoveredEndpoints.add(url)
                    }
                    activity?.runOnUiThread {
                        if (isAdded) {
                            btnCapturedApis.text = "الروابط (${discoveredEndpoints.size})"
                        }
                    }
                }
                return super.shouldInterceptRequest(view, request)
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                CookieManager.getInstance().flush()
                if (url != null) {
                    etUrl.setText(url)
                }
                injectSnifferJs()
            }
        }

        view.findViewById<Button>(R.id.btnBrowserGo).setOnClickListener {
            var target = etUrl.text.toString().trim()
            if (!target.startsWith("http://") && !target.startsWith("https://")) {
                target = "http://$target"
            }
            webView.loadUrl(target)
        }

        view.findViewById<Button>(R.id.btnScrapeDom).setOnClickListener {
            CookieManager.getInstance().flush()
            scrapeCurrentPageDom(silent = false)
        }

        btnAutoBrowserWatch.setOnClickListener {
            autoWatchActive = !autoWatchActive
            if (autoWatchActive) {
                btnAutoBrowserWatch.text = "قراءة تلقائية: نشط"
                autoHandler.removeCallbacks(autoWatchRunnable)
                autoHandler.post(autoWatchRunnable)
                Toast.makeText(requireContext(), "تم تفعيل القراءة التلقائية لجدول المتصفح!", Toast.LENGTH_SHORT).show()
            } else {
                btnAutoBrowserWatch.text = "قراءة تلقائية: إيقاف"
                autoHandler.removeCallbacks(autoWatchRunnable)
            }
        }

        btnCapturedApis.setOnClickListener {
            showDiscoveredApisDialog()
        }

        webView.loadUrl(baseUrl)
    }

    override fun onDestroyView() {
        autoWatchActive = false
        autoHandler.removeCallbacks(autoWatchRunnable)
        super.onDestroyView()
    }

    private fun injectSnifferJs() {
        val js = """
            (function() {
                if (window.__fortexHooked) return;
                window.__fortexHooked = true;
                var origOpen = XMLHttpRequest.prototype.open;
                XMLHttpRequest.prototype.open = function(method, url) {
                    this.__fxUrl = url;
                    return origOpen.apply(this, arguments);
                };
                var origSend = XMLHttpRequest.prototype.send;
                XMLHttpRequest.prototype.send = function() {
                    this.addEventListener('load', function() {
                        try {
                            if (this.responseText && this.responseText.length > 20) {
                                FortexSniffer.onApiPayload(String(this.__fxUrl || ''), String(this.responseText));
                            }
                        } catch(e) {}
                    });
                    return origSend.apply(this, arguments);
                };
            })();
        """.trimIndent()
        webView.evaluateJavascript(js, null)
    }

    private fun scrapeCurrentPageDom(silent: Boolean) {
        if (!isAdded) return
        webView.evaluateJavascript("document.body ? document.body.innerText : ''") { rawJs ->
            if (!isAdded) return@evaluateJavascript
            val unescaped = unescapeJsString(rawJs ?: "")
            val parsed = UniversalTrafficParser.parse(unescaped, "DOM:${webView.url}")
            if (parsed.devices.isNotEmpty()) {
                val count = engine.processSnapshot(parsed)
                db.saveLastRawResponse(unescaped, "DOM:${webView.url}")
                requireContext().sendBroadcast(Intent(MonitorService.ACTION_DATA_UPDATED).setPackage(requireContext().packageName))
                if (!silent) {
                    Toast.makeText(requireContext(), "تم استخراج وتحديث بيانات $count جهاز بدقة!", Toast.LENGTH_LONG).show()
                }
            } else {
                webView.evaluateJavascript("document.documentElement ? document.documentElement.innerHTML : ''") { htmlJs ->
                    if (!isAdded) return@evaluateJavascript
                    val html = unescapeJsString(htmlJs ?: "")
                    val pHtml = UniversalTrafficParser.parse(html, "HTML:${webView.url}")
                    if (pHtml.devices.isNotEmpty()) {
                        val count = engine.processSnapshot(pHtml)
                        db.saveLastRawResponse(html, "HTML:${webView.url}")
                        requireContext().sendBroadcast(Intent(MonitorService.ACTION_DATA_UPDATED).setPackage(requireContext().packageName))
                        if (!silent) {
                            Toast.makeText(requireContext(), "تم استخراج بيانات $count جهاز من جدول الصفحة!", Toast.LENGTH_LONG).show()
                        }
                    } else if (!silent) {
                        Toast.makeText(requireContext(), "افتح صفحة الأجهزة المتصلة أولاً ثم اضغط (قراءة الصفحة).", Toast.LENGTH_LONG).show()
                    }
                }
            }
        }
    }

    private fun showDiscoveredApisDialog() {
        val list = synchronized(discoveredEndpoints) { discoveredEndpoints.toList() }
        if (list.isEmpty()) {
            Toast.makeText(requireContext(), "سجّل الدخول وافتح صفحة الأجهزة أولاً لالتقاط الروابط.", Toast.LENGTH_SHORT).show()
            return
        }
        val items = list.toTypedArray()
        AlertDialog.Builder(requireContext())
            .setTitle("اختر رابط الإحصائيات لاعتماده في الخلفية")
            .setItems(items) { _, which ->
                val chosen = items[which]
                val cfg = db.getConfig().copy(customEndpoint = chosen)
                db.saveConfig(cfg)
                db.addAuditLog("INFO", "BROWSER", "تم اعتماد رابط الإحصائيات: $chosen")
                Toast.makeText(requireContext(), "تم اعتماد الرابط للمراقبة الخلفية بنجاح!", Toast.LENGTH_LONG).show()
            }
            .setNegativeButton("إغلاق", null)
            .show()
    }

    private fun unescapeJsString(js: String): String {
        var s = js
        if (s.startsWith("\"") && s.endsWith("\"") && s.length >= 2) {
            s = s.substring(1, s.length - 1)
        }
        return s.replace("\\n", "\n")
            .replace("\\t", "\t")
            .replace("\\\"", "\"")
            .replace("\\u003C", "<")
            .replace("\\u003E", ">")
            .replace("\\\\", "\\")
    }

    inner class SnifferBridge {
        @JavascriptInterface
        fun onApiPayload(url: String, body: String) {
            val parsed = UniversalTrafficParser.parse(body, "XHR:$url")
            if (parsed.devices.isNotEmpty()) {
                engine.processSnapshot(parsed)
                db.saveLastRawResponse(body, "XHR:$url")
                val cfg = db.getConfig()
                if (cfg.customEndpoint.isBlank() && url.isNotBlank()) {
                    val full = if (url.startsWith("http")) url else "${cfg.baseUrl}/${url.trimStart('/')}"
                    db.saveConfig(cfg.copy(customEndpoint = full))
                    db.addAuditLog("INFO", "SNIFFER", "اكتشاف تلقائي لرابط أجهزة فورتكس: $full")
                }
                context?.let { ctx ->
                    ctx.sendBroadcast(Intent(MonitorService.ACTION_DATA_UPDATED).setPackage(ctx.packageName))
                }
            }
        }
    }
}
