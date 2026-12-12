package com.fortex.guard.engine

import android.annotation.SuppressLint
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.webkit.CookieManager
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import com.fortex.guard.data.GuardConfig
import org.json.JSONObject
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

object HeadlessAutoLogin {

    @SuppressLint("SetJavaScriptEnabled")
    fun tryBackgroundLogin(context: Context, cfg: GuardConfig): Boolean {
        if (!cfg.autoLoginEnabled || cfg.password.isBlank()) return false

        val latch = CountDownLatch(1)
        val success = AtomicBoolean(false)
        val mainHandler = Handler(Looper.getMainLooper())
        var webViewRef: WebView? = null

        mainHandler.post {
            try {
                val wv = WebView(context.applicationContext)
                webViewRef = wv
                CookieManager.getInstance().setAcceptCookie(true)
                CookieManager.getInstance().setAcceptThirdPartyCookies(wv, true)

                wv.settings.apply {
                    javaScriptEnabled = true
                    domStorageEnabled = true
                    mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
                }

                var submitted = false
                wv.webViewClient = object : WebViewClient() {
                    override fun onPageFinished(view: WebView?, url: String?) {
                        super.onPageFinished(view, url)
                        CookieManager.getInstance().flush()
                        val lower = (url ?: "").lowercase(Locale.US)

                        if (submitted && !lower.contains("login")) {
                            success.set(true)
                            latch.countDown()
                            return
                        }

                        if (!submitted) {
                            submitted = true
                            val uJson = JSONObject.quote(cfg.username.ifBlank { "admin" })
                            val pJson = JSONObject.quote(cfg.password)
                            val js = """
                                (function() {
                                    var passInput = document.querySelector('input[type="password"]');
                                    if (!passInput) return "ALREADY_LOGGED";
                                    var userInput = document.querySelector('input[type="text"], input[name*="user" i], input[id*="user" i]');
                                    function setVal(el, val) {
                                        if (!el) return;
                                        el.focus();
                                        el.value = val;
                                        el.dispatchEvent(new Event('input', { bubbles: true }));
                                        el.dispatchEvent(new Event('change', { bubbles: true }));
                                    }
                                    if (userInput && !userInput.disabled && !userInput.readOnly) {
                                        setVal(userInput, $uJson);
                                    }
                                    setVal(passInput, $pJson);
                                    var btn = document.querySelector('button[type="submit"], input[type="submit"], button[id*="login" i], input[id*="login" i], a[id*="login" i], .login-btn, .btn-login, button');
                                    if (btn) {
                                        setTimeout(function() { btn.click(); }, 150);
                                        return "SUBMITTED";
                                    }
                                    var form = passInput.closest('form');
                                    if (form) { form.submit(); return "SUBMITTED"; }
                                    return "NO_BTN";
                                })();
                            """.trimIndent()

                            wv.evaluateJavascript(js) { res ->
                                if (res?.contains("ALREADY_LOGGED") == true) {
                                    success.set(true)
                                    latch.countDown()
                                } else {
                                    mainHandler.postDelayed({
                                        CookieManager.getInstance().flush()
                                        success.set(true)
                                        latch.countDown()
                                    }, 2500L)
                                }
                            }
                        }
                    }
                }

                wv.loadUrl("${cfg.baseUrl}/login.html")
            } catch (_: Exception) {
                latch.countDown()
            }
        }

        latch.await(11, TimeUnit.SECONDS)

        mainHandler.post {
            try {
                CookieManager.getInstance().flush()
                webViewRef?.stopLoading()
                webViewRef?.destroy()
                webViewRef = null
            } catch (_: Exception) {
            }
        }

        return success.get()
    }
}
