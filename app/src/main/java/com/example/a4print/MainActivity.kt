package com.example.a4print   // <- আপনার প্রজেক্টের package নাম দিন

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.print.PrintAttributes
import android.print.PrintManager
import android.util.Base64
import android.webkit.JavascriptInterface
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URL

class MainActivity : Activity() {

    private lateinit var web: WebView
    private var fileCb: ValueCallback<Array<Uri>>? = null
    private val reqFile = 1

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        web = WebView(this)
        setContentView(web)
        web.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            allowFileAccess = true
            mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
        }
        web.addJavascriptInterface(PrintBridge(), "AndroidPrint")
        web.webViewClient = WebViewClient()
        web.webChromeClient = object : WebChromeClient() {
            override fun onShowFileChooser(
                view: WebView, callback: ValueCallback<Array<Uri>>, params: FileChooserParams
            ): Boolean {
                fileCb?.onReceiveValue(null)
                fileCb = callback
                return try {
                    startActivityForResult(params.createIntent(), reqFile); true
                } catch (e: Exception) { fileCb = null; false }
            }
        }
        web.loadUrl("file:///android_asset/index.html")
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == reqFile) {
            fileCb?.onReceiveValue(WebChromeClient.FileChooserParams.parseResult(resultCode, data))
            fileCb = null
        }
    }

    private fun js(code: String) = runOnUiThread { web.evaluateJavascript(code, null) }

    private fun ippBody(uri: String, data: ByteArray): ByteArray {
        val o = ByteArrayOutputStream()
        fun attr(tag: Int, name: String, value: String) {
            val n = name.toByteArray(); val v = value.toByteArray()
            o.write(tag); o.write(n.size shr 8); o.write(n.size and 255); o.write(n)
            o.write(v.size shr 8); o.write(v.size and 255); o.write(v)
        }
        o.write(byteArrayOf(2, 0, 0, 2, 0, 0, 0, 1, 1))      // IPP 2.0, Print-Job, id 1, operation attrs
        attr(0x47, "attributes-charset", "utf-8")
        attr(0x48, "attributes-natural-language", "en")
        attr(0x45, "printer-uri", uri)
        attr(0x42, "requesting-user-name", "user")
        attr(0x49, "document-format", "image/jpeg")
        o.write(3)                                             // end of attributes
        o.write(data)
        return o.toByteArray()
    }

    inner class PrintBridge {
        // ডিভাইসের নিজের প্রিন্ট স্ক্রিন
        @JavascriptInterface
        fun print() {
            runOnUiThread {
                val pm = getSystemService(PRINT_SERVICE) as PrintManager
                val attrs = PrintAttributes.Builder()
                    .setMediaSize(PrintAttributes.MediaSize.ISO_A4)
                    .setMinMargins(PrintAttributes.Margins.NO_MARGINS).build()
                pm.print("A4 Page", web.createPrintDocumentAdapter("A4 Page"), attrs)
            }
        }

        // IP তে সংযোগ আছে কি না দেখা
        @JavascriptInterface
        fun ping(ip: String) {
            Thread {
                var ok = false; var info = ""
                for (p in intArrayOf(631, 9100, 80, 443)) {
                    try {
                        Socket().use { it.connect(InetSocketAddress(ip, p), 2500) }
                        ok = true; info = "port $p"; break
                    } catch (e: Exception) { }
                }
                js("window.onPing($ok,${JSONObject.quote(info)})")
            }.start()
        }

        // IPP দিয়ে সরাসরি প্রিন্টারে পাঠানো (JPEG)
        @JavascriptInterface
        fun sendIpp(ip: String, b64: String) {
            Thread {
                val data = Base64.decode(b64, Base64.DEFAULT)
                var ok = false; var msg = "সংযোগ হয়নি"
                for (path in arrayOf("/ipp/print", "/ipp", "/ipp/printer")) {
                    try {
                        val body = ippBody("ipp://$ip:631$path", data)
                        val c = URL("http://$ip:631$path").openConnection() as HttpURLConnection
                        c.requestMethod = "POST"; c.doOutput = true
                        c.connectTimeout = 5000; c.readTimeout = 25000
                        c.setRequestProperty("Content-Type", "application/ipp")
                        c.outputStream.use { it.write(body) }
                        val resp = c.inputStream.use { it.readBytes() }
                        if (resp.size > 3) {
                            val code = ((resp[2].toInt() and 255) shl 8) or (resp[3].toInt() and 255)
                            if (code < 0x100) { ok = true; break } else msg = "প্রিন্টারের উত্তর: 0x" + Integer.toHexString(code)
                        }
                    } catch (e: Exception) { msg = e.message ?: msg }
                }
                js("window.onIpp($ok,${JSONObject.quote(msg)})")
            }.start()
        }
    }
}
