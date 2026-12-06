package com.gold.prices

import android.app.Activity
import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricPrompt
import android.os.Build
import android.os.Bundle
import android.os.CancellationSignal
import android.view.WindowManager
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

class MainActivity : Activity() {
    private lateinit var web: WebView
    private val reqCred = 4711

    inner class Bridge {
        @JavascriptInterface
        fun share(text: String) {
            runOnUiThread {
                val i = Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(Intent.EXTRA_TEXT, text)
                }
                startActivity(Intent.createChooser(i, "مشاركة"))
            }
        }

        @JavascriptInterface
        fun http(id: String, method: String, url: String, headersJson: String, body: String) {
            Thread {
                var status = 0
                var text = ""
                try {
                    val c = URL(url).openConnection() as HttpURLConnection
                    c.requestMethod = method
                    c.connectTimeout = 20000
                    c.readTimeout = 20000
                    c.useCaches = false
                    val h = JSONObject(headersJson)
                    val keys = h.keys()
                    while (keys.hasNext()) {
                        val k = keys.next()
                        c.setRequestProperty(k, h.getString(k))
                    }
                    if (body.isNotEmpty()) {
                        c.doOutput = true
                        c.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
                    }
                    status = c.responseCode
                    val stream = if (status in 200..399) c.inputStream else c.errorStream
                    text = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""
                } catch (e: Exception) {
                    status = 0
                    text = e.message ?: "error"
                }
                val js = "window.__net(" + JSONObject.quote(id) + "," + status + "," + JSONObject.quote(text) + ")"
                runOnUiThread { web.evaluateJavascript(js, null) }
            }.start()
        }

        // هل الموبايل عليه قفل (بصمة / وجه / رقم سري / نقش)؟
        @JavascriptInterface
        fun canAuth(): String {
            val km = getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager
            return if (km.isDeviceSecure) "ok" else "none"
        }

        @JavascriptInterface
        fun authenticate() {
            runOnUiThread { doAuth() }
        }

        // منع لقطات الشاشة وإخفاء المعاينة في قائمة التطبيقات الأخيرة
        @JavascriptInterface
        fun setSecure(on: Boolean) {
            getSharedPreferences("gold", MODE_PRIVATE).edit().putBoolean("secure", on).apply()
            runOnUiThread { applySecure(on) }
        }
    }

    private fun applySecure(on: Boolean) {
        if (on) {
            window.setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE)
        } else {
            window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
        }
    }

    private fun jsAuth(ok: Boolean, msg: String) {
        val js = "window.__auth(" + ok + "," + JSONObject.quote(msg) + ")"
        runOnUiThread { web.evaluateJavascript(js, null) }
    }

    private fun doAuth() {
        if (Build.VERSION.SDK_INT >= 29) {
            val builder = BiometricPrompt.Builder(this)
                .setTitle("فتح الخزنة الذهبية")
                .setSubtitle("استخدم البصمة أو الوجه أو رقم الموبايل السري")
            if (Build.VERSION.SDK_INT >= 30) {
                builder.setAllowedAuthenticators(
                    BiometricManager.Authenticators.BIOMETRIC_WEAK or BiometricManager.Authenticators.DEVICE_CREDENTIAL
                )
            } else {
                @Suppress("DEPRECATION")
                builder.setDeviceCredentialAllowed(true)
            }
            val prompt = builder.build()
            prompt.authenticate(
                CancellationSignal(),
                mainExecutor,
                object : BiometricPrompt.AuthenticationCallback() {
                    override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult?) {
                        jsAuth(true, "")
                    }

                    override fun onAuthenticationError(errorCode: Int, errString: CharSequence?) {
                        jsAuth(false, errString?.toString() ?: "تم الإلغاء")
                    }
                }
            )
        } else {
            // أندرويد 7 و8 و9: شاشة التحقق بالرقم السري / النقش (وبعض الأجهزة بتقبل البصمة فيها)
            val km = getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager
            @Suppress("DEPRECATION")
            val intent = km.createConfirmDeviceCredentialIntent("فتح الخزنة الذهبية", "أدخل رقم الموبايل السري أو النقش")
            if (intent == null) {
                jsAuth(true, "")
            } else {
                @Suppress("DEPRECATION")
                startActivityForResult(intent, reqCred)
            }
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == reqCred) {
            if (resultCode == RESULT_OK) jsAuth(true, "") else jsAuth(false, "تم الإلغاء")
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        applySecure(getSharedPreferences("gold", MODE_PRIVATE).getBoolean("secure", false))
        web = WebView(this)
        setContentView(web)
        web.settings.javaScriptEnabled = true
        web.settings.domStorageEnabled = true
        web.settings.allowFileAccess = true
        web.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                val u = request?.url ?: return false
                if (u.scheme == "mailto") {
                    try {
                        startActivity(Intent(Intent.ACTION_SENDTO, u))
                    } catch (e: Exception) {
                    }
                    return true
                }
                return false
            }
        }
        web.webChromeClient = WebChromeClient()
        web.addJavascriptInterface(Bridge(), "Android")
        web.loadUrl("file:///android_asset/index.html")
    }

    override fun onPause() {
        super.onPause()
        web.evaluateJavascript("window.__bg&&window.__bg()", null)
    }

    override fun onResume() {
        super.onResume()
        web.evaluateJavascript("window.__fg&&window.__fg()", null)
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (web.canGoBack()) web.goBack() else super.onBackPressed()
    }
}
