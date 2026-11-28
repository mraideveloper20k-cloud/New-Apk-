package com.example.a4print   // <- আপনার প্রজেক্টের package নাম দিন

import android.app.Activity
import android.content.ContentValues
import android.content.Intent
import android.net.Uri
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.os.Bundle
import android.provider.MediaStore
import android.print.PrintAttributes
import android.print.PrintManager
import android.util.Base64
import android.webkit.JavascriptInterface
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URL
import kotlin.math.max

class MainActivity : Activity() {

    private lateinit var web: WebView
    private val reqPick = 2
    private val reqCam = 3
    private var camUri: Uri? = null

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
        web.webViewClient = object : WebViewClient() {
            // ফেসবুক/হোয়াটসঅ্যাপের লিংক অ্যাপের ভেতরে না খুলে বাইরে খুলবে
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                val u = request.url
                if (u.scheme == "http" || u.scheme == "https") {
                    try { startActivity(Intent(Intent.ACTION_VIEW, u)) } catch (e: Exception) { }
                    return true
                }
                return false
            }
        }
        web.webChromeClient = object : WebChromeClient() {
            override fun onShowFileChooser(
                view: WebView, callback: ValueCallback<Array<Uri>>, params: FileChooserParams
            ): Boolean {
                callback.onReceiveValue(null)   // WebView-এর নিজের পিকার বাদ, নিচের নিজস্ব পিকার চলবে
                pickImages()
                return true
            }
        }
        web.loadUrl("file:///android_asset/index.html")
    }

    private fun pickImages() {
        val i = Intent(Intent.ACTION_GET_CONTENT).apply {
            type = "image/*"
            addCategory(Intent.CATEGORY_OPENABLE)
            putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
        }
        try { startActivityForResult(Intent.createChooser(i, "ছবি বাছুন"), reqPick) } catch (e: Exception) { }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == reqPick && resultCode == RESULT_OK && data != null) {
            val uris = ArrayList<Uri>()
            val cd = data.clipData
            if (cd != null) { for (k in 0 until cd.itemCount) uris.add(cd.getItemAt(k).uri) }
            else data.data?.let { uris.add(it) }
            deliver(uris)
        } else if (requestCode == reqCam) {
            val u = camUri
            camUri = null
            if (u != null) {
                if (resultCode == RESULT_OK) deliver(arrayListOf(u))
                else try { contentResolver.delete(u, null, null) } catch (e: Exception) { }
            }
        }
    }

    // বাছা/তোলা ছবিগুলো পেজের #file ইনপুটে পাঠায়
    private fun deliver(uris: List<Uri>) {
        Thread {
            val arr = JSONArray()
            for (u in uris) { try { loadScaled(u)?.let { arr.put(it) } } catch (e: Throwable) { } }
            if (arr.length() > 0) {
                js("(function(list){var dt=new DataTransfer();list.forEach(function(d,i){var p=d.split(','),m=p[0].split(':')[1].split(';')[0],bin=atob(p[1]),u=new Uint8Array(bin.length);for(var k=0;k<bin.length;k++)u[k]=bin.charCodeAt(k);dt.items.add(new File([u],'img'+i+(m==='image/png'?'.png':'.jpg'),{type:m}))});var f=document.getElementById('file');f.files=dt.files;f.dispatchEvent(new Event('change'))})(" + arr.toString() + ")")
            }
        }.start()
    }

    // ছবি ছোট করে (সর্বোচ্চ ২০০০px) ঘুরিয়ে ঠিক করে data URL বানায়
    private fun loadScaled(uri: Uri): String? {
        val cr = contentResolver
        val bo = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        cr.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bo) }
        var s = 1
        while (max(bo.outWidth, bo.outHeight) / s > 2000) s *= 2
        val o = BitmapFactory.Options().apply { inSampleSize = s }
        var bmp = cr.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, o) } ?: return null
        val deg = cr.openInputStream(uri)?.use {
            when (ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION, 1)) {
                6 -> 90; 3 -> 180; 8 -> 270; else -> 0
            }
        } ?: 0
        if (deg != 0) {
            val m = Matrix(); m.postRotate(deg.toFloat())
            bmp = Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, m, true)
        }
        val png = cr.getType(uri) == "image/png"
        val out = ByteArrayOutputStream()
        bmp.compress(if (png) Bitmap.CompressFormat.PNG else Bitmap.CompressFormat.JPEG, 88, out)
        val mime = if (png) "image/png" else "image/jpeg"
        return "data:$mime;base64," + Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
    }

    private fun js(code: String) = runOnUiThread { web.evaluateJavascript(code, null) }

    private fun ippBody(uri: String, data: ByteArray, copies: Int): ByteArray {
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
        // job attributes: copies
        val cn = "copies".toByteArray()
        o.write(2); o.write(0x21); o.write(0); o.write(cn.size); o.write(cn)
        o.write(0); o.write(4); o.write(0); o.write(0); o.write(0); o.write(copies)
        o.write(3)                                             // end of attributes
        o.write(data)
        return o.toByteArray()
    }

    inner class PrintBridge {
        // ডিভাইসের নিজের প্রিন্ট স্ক্রিন
        @JavascriptInterface
        fun print(size: String, landscape: Boolean) {
            runOnUiThread {
                val pm = getSystemService(PRINT_SERVICE) as PrintManager
                var ms = when (size) {
                    "A5" -> PrintAttributes.MediaSize.ISO_A5
                    "A3" -> PrintAttributes.MediaSize.ISO_A3
                    "LT" -> PrintAttributes.MediaSize.NA_LETTER
                    else -> PrintAttributes.MediaSize.ISO_A4
                }
                if (landscape) ms = ms.asLandscape()
                val attrs = PrintAttributes.Builder().setMediaSize(ms)
                    .setMinMargins(PrintAttributes.Margins.NO_MARGINS).build()
                pm.print("A4 Page", web.createPrintDocumentAdapter("A4 Page"), attrs)
            }
        }

        // বাইরের লিংক (Facebook, WhatsApp) খোলা
        @JavascriptInterface
        fun openUrl(url: String) {
            runOnUiThread {
                try {
                    if (url.startsWith("https://") || url.startsWith("http://"))
                        startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
                } catch (e: Exception) { }
            }
        }

        // ক্যামেরা দিয়ে ছবি তোলা
        @JavascriptInterface
        fun camera() {
            runOnUiThread {
                try {
                    val v = ContentValues().apply {
                        put(MediaStore.Images.Media.DISPLAY_NAME, "a4print_" + System.currentTimeMillis() + ".jpg")
                        put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
                    }
                    val u = contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, v)
                    camUri = u
                    val i = Intent(MediaStore.ACTION_IMAGE_CAPTURE).putExtra(MediaStore.EXTRA_OUTPUT, u)
                    i.addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    startActivityForResult(i, reqCam)
                } catch (e: Exception) {
                    js("alert('ক্যামেরা চালু করা যায়নি')")
                }
            }
        }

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
        fun sendIpp(ip: String, b64: String, copies: Int) {
            Thread {
                val data = Base64.decode(b64, Base64.DEFAULT)
                var ok = false; var msg = "সংযোগ হয়নি"
                for (path in arrayOf("/ipp/print", "/ipp", "/ipp/printer")) {
                    try {
                        val body = ippBody("ipp://$ip:631$path", data, copies)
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
