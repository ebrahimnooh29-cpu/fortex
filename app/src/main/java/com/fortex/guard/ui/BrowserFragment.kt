package com.fortex.guard.ui

import android.annotation.SuppressLint
import android.content.Intent
import android.graphics.Color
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
import com.fortex.guard.engine.ModemClient
import com.fortex.guard.engine.UniversalTrafficParser
import com.fortex.guard.service.MonitorService
import org.json.JSONObject
import java.util.Locale

class BrowserFragment : Fragment() {

    private lateinit var db: GuardDatabase
    private lateinit var engine: AccuracyEngine
    private lateinit var webView: WebView
    private lateinit var etUrl: EditText
    private lateinit var btnCapturedApis: Button
    private lateinit var btnAutoBrowserWatch: Button

    private val modemClient = ModemClient()
    private val discoveredEndpoints = LinkedHashSet<String>()
    private val autoHandler = Handler(Looper.getMainLooper())
    private var autoWatchActive = false
    private var lastAutoLoginAttemptAt = 0L
    private var hasRedirectedAfterLogin = false

    private val autoWatchRunnable = object : Runnable {
        override fun run() {
            if (!autoWatchActive || !isAdded) return
            scrapeCurrentPageTable(silent = true)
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

        val cfg = db.getConfig()
        val initialUrl = cfg.usagePageUrl.ifBlank { cfg.baseUrl }
        etUrl.setText(initialUrl)

        webView.setBackgroundColor(Color.WHITE)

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
            cacheMode = WebSettings.LOAD_DEFAULT
        }

        webView.addJavascriptInterface(SnifferBridge(), "FortexSniffer")
        webView.webChromeClient = WebChromeClient()

        webView.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(view: WebView?, request: WebResourceRequest?): WebResourceResponse? {
                val url = request?.url?.toString() ?: return super.shouldInterceptRequest(view, request)
                val lower = url.lowercase(Locale.US)
                if ((lower.contains("api.cgi") || lower.contains("/api/") || lower.contains("goform") || lower.contains("reqproc") ||
                            lower.contains("limit_list") || lower.contains("clients_info") || lower.contains("host-list") ||
                            lower.contains("station_list") || lower.contains("traffic")) &&
                    !lower.endsWith(".js") && !lower.endsWith(".css") && !lower.endsWith(".png") && !lower.endsWith(".ico")
                ) {
                    val clean = modemClient.stripCacheBuster(url)
                    synchronized(discoveredEndpoints) {
                        discoveredEndpoints.add(clean)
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
                    val origin = Regex("^(https?://[^/]+)").find(url)?.groupValues?.get(1)
                    if (origin != null && (origin.contains("mobile.router") || origin.contains("192.168."))) {
                        val currentCfg = db.getConfig()
                        if (currentCfg.baseUrl != origin) {
                            db.saveConfig(currentCfg.copy(baseUrl = origin))
                        }
                    }
                }
                injectSnifferJs()

                val currentCfg = db.getConfig()
                val lowerUrl = (url ?: "").lowercase(Locale.US)
                if (currentCfg.autoLoginEnabled && currentCfg.password.isNotBlank()) {
                    if (lowerUrl.contains("login") || lowerUrl.endsWith("/")) {
                        val now = System.currentTimeMillis()
                        if (now - lastAutoLoginAttemptAt > 6000L) {
                            lastAutoLoginAttemptAt = now
                            webView.postDelayed({ attemptAutoLogin(silent = true) }, 700L)
                        }
                    }
                }

                if (!lowerUrl.contains("login") && currentCfg.usagePageUrl.isNotBlank() && !hasRedirectedAfterLogin) {
                    if (!lowerUrl.contains(currentCfg.usagePageUrl.lowercase(Locale.US))) {
                        hasRedirectedAfterLogin = true
                        webView.postDelayed({
                            if (isAdded) webView.loadUrl(currentCfg.usagePageUrl)
                        }, 900L)
                    }
                }
            }
        }

        view.findViewById<Button>(R.id.btnBrowserGo).setOnClickListener {
            var target = etUrl.text.toString().trim()
            if (!target.startsWith("http://", true) && !target.startsWith("https://", true)) {
                target = "http://$target"
            }
            webView.loadUrl(target)
        }

        view.findViewById<Button>(R.id.btnBrowserReload).setOnClickListener {
            webView.reload()
        }

        view.findViewById<Button>(R.id.btnScrapeDom).setOnClickListener {
            CookieManager.getInstance().flush()
            scrapeCurrentPageTable(silent = false)
        }

        view.findViewById<Button>(R.id.btnAutoLoginNow).setOnClickListener {
            attemptAutoLogin(silent = false)
        }

        view.findViewById<Button>(R.id.btnGoUsagePage).setOnClickListener {
            navigateToUsagePage()
        }

        btnAutoBrowserWatch.setOnClickListener {
            autoWatchActive = !autoWatchActive
            db.setBrowserAutoWatch(autoWatchActive)
            updateAutoWatchUi()
            if (autoWatchActive) {
                autoHandler.removeCallbacks(autoWatchRunnable)
                autoHandler.post(autoWatchRunnable)
                Toast.makeText(requireContext(), "تم تفعيل القراءة التلقائية للجدول!", Toast.LENGTH_SHORT).show()
            } else {
                autoHandler.removeCallbacks(autoWatchRunnable)
            }
        }

        btnCapturedApis.setOnClickListener {
            showDiscoveredApisDialog()
        }

        autoWatchActive = db.isBrowserAutoWatchEnabled()
        updateAutoWatchUi()
        if (autoWatchActive) {
            autoHandler.postDelayed(autoWatchRunnable, 2000L)
        }

        webView.loadUrl(initialUrl)
    }

    override fun onDestroyView() {
        autoHandler.removeCallbacks(autoWatchRunnable)
        super.onDestroyView()
    }

    private fun updateAutoWatchUi() {
        btnAutoBrowserWatch.text = if (autoWatchActive) "تلقائي: نشط" else "تلقائي: إيقاف"
    }

    private fun attemptAutoLogin(silent: Boolean) {
        if (!isAdded) return
        val cfg = db.getConfig()
        if (cfg.password.isBlank()) {
            if (!silent) {
                Toast.makeText(requireContext(), "أدخل كلمة مرور المودم في تبويب الإعدادات أولاً.", Toast.LENGTH_LONG).show()
            }
            return
        }

        val userJson = JSONObject.quote(cfg.username.ifBlank { "admin" })
        val passJson = JSONObject.quote(cfg.password)

        val js = """
            (function() {
                var passInput = document.querySelector('input[type="password"]');
                if (!passInput) return "NO_LOGIN_FORM";
                var userInput = document.querySelector('input[type="text"], input[name*="user" i], input[id*="user" i]');
                function setVal(el, val) {
                    if (!el) return;
                    el.focus();
                    el.value = val;
                    el.dispatchEvent(new Event('input', { bubbles: true }));
                    el.dispatchEvent(new Event('change', { bubbles: true }));
                    el.dispatchEvent(new KeyboardEvent('keyup', { bubbles: true }));
                }
                if (userInput && !userInput.disabled && !userInput.readOnly) {
                    setVal(userInput, $userJson);
                }
                setVal(passInput, $passJson);
                var btn = document.querySelector('button[type="submit"], input[type="submit"], button[id*="login" i], input[id*="login" i], a[id*="login" i], .login-btn, .btn-login, button');
                if (btn) {
                    setTimeout(function() { btn.click(); }, 180);
                    return "SUBMITTED";
                }
                var form = passInput.closest('form');
                if (form) {
                    form.submit();
                    return "FORM_SUBMITTED";
                }
                return "FILLED_ONLY";
            })();
        """.trimIndent()

        webView.evaluateJavascript(js) { res ->
            if (!isAdded || silent) return@evaluateJavascript
            when {
                res?.contains("SUBMITTED") == true -> Toast.makeText(requireContext(), "تم إدخال كلمة المرور وتسجيل الدخول تلقائياً", Toast.LENGTH_SHORT).show()
                res?.contains("FILLED_ONLY") == true -> Toast.makeText(requireContext(), "تمت تعبئة كلمة المرور — اضغط زر الدخول", Toast.LENGTH_SHORT).show()
                else -> Toast.makeText(requireContext(), "أنت مسجّل الدخول بالفعل أو لا يوجد نموذج دخول في هذه الصفحة.", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun navigateToUsagePage() {
        val cfg = db.getConfig()
        if (cfg.usagePageUrl.isNotBlank()) {
            webView.loadUrl(cfg.usagePageUrl)
            return
        }
        val js = """
            (function() {
                var candidates = document.querySelectorAll('a, li, div, span, button');
                var targets = ['حد بيانات المستخدم', 'خطة البيانات', 'user data limit', 'data plan', 'data limit'];
                for (var i = 0; i < candidates.length; i++) {
                    var txt = (candidates[i].innerText || '').trim().toLowerCase();
                    for (var t = 0; t < targets.length; t++) {
                        if (txt === targets[t] || (txt.length < 30 && txt.indexOf(targets[t]) !== -1)) {
                            candidates[i].click();
                            return "CLICKED:" + txt;
                        }
                    }
                }
                return "NOT_FOUND";
            })();
        """.trimIndent()
        webView.evaluateJavascript(js) { res ->
            if (!isAdded) return@evaluateJavascript
            if (res?.contains("CLICKED") == true) {
                Toast.makeText(requireContext(), "تم الانتقال لقسم خطة البيانات", Toast.LENGTH_SHORT).show()
            } else {
                Toast.makeText(requireContext(), "افتح صفحة حد بيانات المستخدم ثم يمكنك حفظ رابطها في الإعدادات.", Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun injectSnifferJs() {
        val js = """
            (function() {
                if (window.__fortexHookedV2) return;
                window.__fortexHookedV2 = true;
                var origOpen = XMLHttpRequest.prototype.open;
                XMLHttpRequest.prototype.open = function(method, url) {
                    this.__fxUrl = url;
                    return origOpen.apply(this, arguments);
                };
                var origSend = XMLHttpRequest.prototype.send;
                XMLHttpRequest.prototype.send = function() {
                    this.addEventListener('load', function() {
                        try {
                            if (this.responseText && this.responseText.length > 10) {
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

    private fun scrapeCurrentPageTable(silent: Boolean) {
        if (!isAdded) return
        val tableExtractorJs = """
            (function() {
                var headers = [];
                var rows = [];
                var tables = document.querySelectorAll('table');
                for (var t = 0; t < tables.length; t++) {
                    var ths = tables[t].querySelectorAll('th');
                    if (ths.length >= 3 && headers.length === 0) {
                        for (var h = 0; h < ths.length; h++) {
                            headers.push((ths[h].innerText || '').replace(/\s+/g, ' ').trim());
                        }
                    }
                    var trs = tables[t].querySelectorAll('tr');
                    for (var i = 0; i < trs.length; i++) {
                        var tds = trs[i].querySelectorAll('td');
                        if (tds.length >= 3) {
                            var r = [];
                            for (var j = 0; j < tds.length; j++) {
                                r.push((tds[j].innerText || '').replace(/\s+/g, ' ').trim());
                            }
                            rows.push(r);
                        }
                    }
                }
                return JSON.stringify({ headers: headers, rows: rows });
            })();
        """.trimIndent()

        webView.evaluateJavascript(tableExtractorJs) { rawJs ->
            if (!isAdded) return@evaluateJavascript
            val jsonStr = unescapeJsString(rawJs ?: "")
            val parsed = UniversalTrafficParser.parseStructuredDomTable(jsonStr, "DOM:${webView.url}")
            if (parsed.devices.isNotEmpty()) {
                val count = engine.processSnapshot(parsed)
                db.saveLastRawResponse(jsonStr, "DOM-TABLE:${webView.url}")
                requireContext().sendBroadcast(Intent(MonitorService.ACTION_DATA_UPDATED).setPackage(requireContext().packageName))
                if (!silent) {
                    Toast.makeText(requireContext(), "تمت قراءة عمود الاستخدام الحالي لـ $count جهاز بدقة!", Toast.LENGTH_LONG).show()
                }
            } else if (!silent) {
                Toast.makeText(requireContext(), "افتح صفحة (حد بيانات المستخدم) أولاً ثم اضغط قراءة الجدول.", Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun showDiscoveredApisDialog() {
        val list = synchronized(discoveredEndpoints) { discoveredEndpoints.toList() }
        if (list.isEmpty()) {
            Toast.makeText(requireContext(), "سجّل الدخول وافتح صفحة حد بيانات المستخدم لالتقاط الروابط.", Toast.LENGTH_SHORT).show()
            return
        }
        val items = list.toTypedArray()
        AlertDialog.Builder(requireContext())
            .setTitle("اختر رابط الإحصائيات (يفضل get_user_data_limit_list)")
            .setItems(items) { _, which ->
                val chosen = modemClient.stripCacheBuster(items[which])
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
            val lowerUrl = url.lowercase(Locale.US)
            if (UniversalTrafficParser.isSessionExpiredResponse(body)) return

            if (lowerUrl.contains("get_conn_clients_info")) {
                val presence = UniversalTrafficParser.parsePresence(body)
                if (presence.isNotEmpty()) {
                    db.updatePresenceList(presence)
                    context?.let { ctx ->
                        ctx.sendBroadcast(Intent(MonitorService.ACTION_DATA_UPDATED).setPackage(ctx.packageName))
                    }
                }
                return
            }

            if (lowerUrl.contains("limit_enable") || lowerUrl.contains("login") ||
                lowerUrl.contains("wifi_mac") || lowerUrl.contains("sysinfo") ||
                lowerUrl.contains("language")
            ) {
                return
            }

            val isTrafficEndpoint = lowerUrl.contains("data_limit_list") ||
                lowerUrl.contains("host-list") ||
                lowerUrl.contains("station_list") ||
                lowerUrl.contains("traffic") ||
                lowerUrl.contains("statistics")

            if (!isTrafficEndpoint) return

            val parsed = UniversalTrafficParser.parseTraffic(body, "XHR:$url")
            if (parsed.devices.isNotEmpty()) {
                engine.processSnapshot(parsed)
                db.saveLastRawResponse(body, "XHR:$url")

                val cfg = db.getConfig()
                val fullClean = modemClient.stripCacheBuster(
                    if (url.startsWith("http", true)) url else "${cfg.baseUrl}/${url.trimStart('/')}"
                )
                if (lowerUrl.contains("data_limit_list") && cfg.customEndpoint != fullClean) {
                    db.saveConfig(cfg.copy(customEndpoint = fullClean))
                    db.addAuditLog("INFO", "SNIFFER", "اكتشاف واعتماد تلقائي لرابط استهلاك فورتكس: $fullClean")
                }
                context?.let { ctx ->
                    ctx.sendBroadcast(Intent(MonitorService.ACTION_DATA_UPDATED).setPackage(ctx.packageName))
                }
            }
        }
    }
}
