package com.example.a4print   // <- আপনার প্রজেক্টের package নাম দিন

import android.app.Activity
import android.content.ClipData
import android.content.ContentValues
import android.content.Intent
import android.net.Uri
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.provider.Settings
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

    // JPEG থেকে সাধারণ PDF (একটা পেজ)
    private fun makePdf(jpg: ByteArray, size: String, land: Boolean): ByteArray {
        val bo = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(jpg, 0, jpg.size, bo)
        var pw: Double; var ph: Double
        when (size) {
            "A5" -> { pw = 419.53; ph = 595.28 }
            "A3" -> { pw = 841.89; ph = 1190.55 }
            "LT" -> { pw = 612.0; ph = 792.0 }
            else -> { pw = 595.28; ph = 841.89 }
        }
        if (land) { val t = pw; pw = ph; ph = t }
        val o = ByteArrayOutputStream()
        val offs = ArrayList<Int>()
        fun w(s: String) = o.write(s.toByteArray(Charsets.ISO_8859_1))
        w("%PDF-1.4\n")
        offs.add(o.size()); w("1 0 obj\n<< /Type /Catalog /Pages 2 0 R >>\nendobj\n")
        offs.add(o.size()); w("2 0 obj\n<< /Type /Pages /Kids [3 0 R] /Count 1 >>\nendobj\n")
        offs.add(o.size()); w("3 0 obj\n<< /Type /Page /Parent 2 0 R /MediaBox [0 0 $pw $ph] /Resources << /XObject << /Im0 5 0 R >> >> /Contents 4 0 R >>\nendobj\n")
        val content = "q $pw 0 0 $ph 0 0 cm /Im0 Do Q"
        offs.add(o.size()); w("4 0 obj\n<< /Length ${content.length} >>\nstream\n$content\nendstream\nendobj\n")
        offs.add(o.size()); w("5 0 obj\n<< /Type /XObject /Subtype /Image /Width ${bo.outWidth} /Height ${bo.outHeight} /ColorSpace /DeviceRGB /BitsPerComponent 8 /Filter /DCTDecode /Length ${jpg.size} >>\nstream\n")
        o.write(jpg); w("\nendstream\nendobj\n")
        val x = o.size()
        w("xref\n0 6\n0000000000 65535 f \n")
        for (f in offs) w(String.format(java.util.Locale.US, "%010d 00000 n \n", f))
        w("trailer\n<< /Size 6 /Root 1 0 R >>\nstartxref\n$x\n%%EOF\n")
        return o.toByteArray()
    }

    // JPEG থেকে PCL5 সাদা-কালো রাস্টার (300 dpi, ডিথারিং সহ)
    private fun makePcl(jpg: ByteArray, size: String, land: Boolean): ByteArray {
        val src = BitmapFactory.decodeByteArray(jpg, 0, jpg.size) ?: throw Exception("ছবি পড়া যায়নি")
        val sw = src.width; val sh = src.height
        val gray = ByteArray(sw * sh)
        val line = IntArray(sw)
        for (y in 0 until sh) {
            src.getPixels(line, 0, sw, 0, y, sw, 1)
            for (x in 0 until sw) {
                val p = line[x]
                val g = (0.299 * ((p shr 16) and 255) + 0.587 * ((p shr 8) and 255) + 0.114 * (p and 255)).toInt()
                gray[y * sw + x] = g.toByte()
            }
        }
        src.recycle()
        var pw: Int; var ph: Int; val code: Int
        when (size) {
            "A5" -> { pw = 1748; ph = 2480; code = 25 }
            "A3" -> { pw = 3508; ph = 4961; code = 27 }
            "LT" -> { pw = 2550; ph = 3300; code = 2 }
            else -> { pw = 2480; ph = 3508; code = 26 }
        }
        if (land) { val t = pw; pw = ph; ph = t }
        val rowBytes = (pw + 7) / 8
        val out = ByteArrayOutputStream()
        fun esc(s: String) = out.write(("\u001B" + s).toByteArray(Charsets.ISO_8859_1))
        esc("%-12345X")
        esc("E")
        esc("&l" + code + "A")
        esc("&l" + (if (land) 1 else 0) + "O")
        esc("&l0E")
        esc("*p0x0Y")
        esc("*t300R")
        esc("*r" + pw + "S")
        esc("*r" + ph + "T")
        esc("*r0F")
        esc("*r1A")
        esc("*b0M")
        var err = FloatArray(pw + 2)
        var next = FloatArray(pw + 2)
        val row = ByteArray(rowBytes)
        for (y in 0 until ph) {
            val sy = (y.toLong() * sh / ph).toInt()
            java.util.Arrays.fill(row, 0.toByte())
            java.util.Arrays.fill(next, 0f)
            for (x in 0 until pw) {
                val sx = (x.toLong() * sw / pw).toInt()
                val g = (gray[sy * sw + sx].toInt() and 255) + err[x + 1]
                val black = g < 128f
                val e = if (black) g else g - 255f
                if (black) row[x shr 3] = (row[x shr 3].toInt() or (0x80 shr (x and 7))).toByte()
                err[x + 2] += e * 7f / 16f
                next[x] += e * 3f / 16f
                next[x + 1] += e * 5f / 16f
                next[x + 2] += e / 16f
            }
            esc("*b" + rowBytes + "W")
            out.write(row)
            val t = err; err = next; next = t
        }
        esc("*rC")
        esc("E")
        esc("%-12345X")
        return out.toByteArray()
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

        // পোর্ট 9100 (RAW) এ সরাসরি পাঠানো: fmt = pcl | pdf | jpg
        @JavascriptInterface
        fun sendRaw(ip: String, b64: String, fmt: String, copies: Int, size: String, landscape: Boolean) {
            Thread {
                var ok = false
                var msg = ""
                try {
                    val jpg = Base64.decode(b64, Base64.DEFAULT)
                    val job: ByteArray = when (fmt) {
                        "pdf" -> makePdf(jpg, size, landscape)
                        "pcl" -> makePcl(jpg, size, landscape)
                        else -> jpg
                    }
                    Socket().use { s ->
                        s.connect(InetSocketAddress(ip, 9100), 5000)
                        val o = s.getOutputStream()
                        for (c in 0 until copies) o.write(job)
                        o.flush()
                        try { s.shutdownOutput() } catch (e: Exception) { }
                        Thread.sleep(600)
                    }
                    ok = true
                } catch (e: java.net.ConnectException) {
                    msg = "পোর্ট 9100 বন্ধ আছে। প্রিন্টারের RAW প্রিন্ট চালু আছে কি না দেখুন"
                } catch (e: java.net.SocketTimeoutException) {
                    msg = "প্রিন্টারে সংযোগ হয়নি (সময় শেষ)"
                } catch (e: Exception) {
                    msg = e.message ?: "পাঠানো যায়নি"
                }
                js("window.onIpp($ok,${JSONObject.quote(msg)})")
            }.start()
        }

        // পেজের ছবি অন্য অ্যাপে (যেমন Canon PRINT Business) পাঠানো বা গ্যালারিতে সেভ
        @JavascriptInterface
        fun shareImages(json: String, pkg: String) {
            Thread {
                try {
                    val arr = JSONArray(json)
                    val uris = ArrayList<Uri>()
                    val stamp = System.currentTimeMillis()
                    for (n in 0 until arr.length()) {
                        val bytes = Base64.decode(arr.getString(n), Base64.DEFAULT)
                        val v = ContentValues().apply {
                            put(MediaStore.Images.Media.DISPLAY_NAME, "a4print_" + stamp + "_" + (n + 1) + ".jpg")
                            put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
                            if (Build.VERSION.SDK_INT >= 29) put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/A4Print")
                        }
                        val u = contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, v) ?: continue
                        contentResolver.openOutputStream(u)?.use { it.write(bytes) }
                        uris.add(u)
                    }
                    if (uris.isEmpty()) { js("alert('ছবি সেভ করা যায়নি')"); return@Thread }
                    if (pkg == "save") { js("alert('গ্যালারিতে (Pictures/A4Print) সেভ হয়েছে')"); return@Thread }
                    runOnUiThread {
                        val i = if (uris.size == 1) Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, uris[0])
                                else Intent(Intent.ACTION_SEND_MULTIPLE).putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
                        i.type = "image/jpeg"
                        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        val cd = ClipData.newUri(contentResolver, "a4print", uris[0])
                        for (m in 1 until uris.size) cd.addItem(ClipData.Item(uris[m]))
                        i.clipData = cd
                        try {
                            if (pkg.isNotEmpty()) {
                                if (pkg == "jp.co.canon.oip.android.opal")
                                    getSharedPreferences("a4", MODE_PRIVATE).edit().putLong("arm", System.currentTimeMillis() + 25000L).apply()
                                i.setPackage(pkg); startActivity(i)
                            }
                            else startActivity(Intent.createChooser(i, "প্রিন্ট বা শেয়ার করুন"))
                        } catch (e: Exception) {
                            i.setPackage(null)
                            try { startActivity(Intent.createChooser(i, "অ্যাপ বাছুন")) } catch (e2: Exception) { }
                        }
                    }
                } catch (e: Exception) {
                    js("alert('পাঠানো যায়নি')")
                }
            }.start()
        }

        // অটো-প্রিন্ট (Accessibility) সার্ভিস চালু আছে কি না
        @JavascriptInterface
        fun autoState(): Boolean {
            val s = Settings.Secure.getString(contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES) ?: return false
            return s.contains(packageName + "/")
        }

        @JavascriptInterface
        fun openAccessibility() {
            runOnUiThread { try { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) } catch (e: Exception) { } }
        }

        @JavascriptInterface
        fun openAppInfo() {
            runOnUiThread {
                try {
                    startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + packageName)))
                } catch (e: Exception) { }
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

        // IP তে কোন কোন পোর্ট খোলা আছে দেখা
        @JavascriptInterface
        fun ping(ip: String) {
            Thread {
                val open = ArrayList<Int>()
                for (p in intArrayOf(631, 80, 443, 9100, 515, 8000, 8080)) {
                    try {
                        Socket().use { it.connect(InetSocketAddress(ip, p), 1500) }
                        open.add(p)
                    } catch (e: Exception) { }
                }
                js("window.onPing(${open.isNotEmpty()},${JSONObject.quote(open.joinToString(","))})")
            }.start()
        }

        // IPP দিয়ে সরাসরি প্রিন্টারে পাঠানো (JPEG), কয়েকটা পোর্টে চেষ্টা করে
        @JavascriptInterface
        fun sendIpp(ip: String, b64: String, copies: Int) {
            Thread {
                val data = Base64.decode(b64, Base64.DEFAULT)
                var ok = false
                var msg = "প্রিন্টারে IPP পোর্ট (631/80/8000/8080) বন্ধ আছে। প্রিন্টারের সেটিংসে IPP প্রিন্ট চালু আছে কি না দেখুন"
                outer@ for (port in intArrayOf(631, 80, 8000, 8080)) {
                    for (path in arrayOf("/ipp/print", "/ipp", "/ipp/printer")) {
                        try {
                            val body = ippBody("ipp://$ip:$port$path", data, copies)
                            val c = URL("http://$ip:$port$path").openConnection() as HttpURLConnection
                            c.requestMethod = "POST"; c.doOutput = true
                            c.connectTimeout = 4000; c.readTimeout = 25000
                            c.setRequestProperty("Content-Type", "application/ipp")
                            c.outputStream.use { it.write(body) }
                            val resp = c.inputStream.use { it.readBytes() }
                            if (resp.size > 3) {
                                val code = ((resp[2].toInt() and 255) shl 8) or (resp[3].toInt() and 255)
                                if (code < 0x100) { ok = true; break@outer }
                                msg = "প্রিন্টারের উত্তর: 0x" + Integer.toHexString(code)
                            }
                        } catch (e: java.net.ConnectException) {
                            continue@outer
                        } catch (e: java.net.SocketTimeoutException) {
                            continue@outer
                        } catch (e: Exception) {
                            msg = "পোর্ট $port এ IPP পাওয়া যায়নি"
                        }
                    }
                }
                js("window.onIpp($ok,${JSONObject.quote(msg)})")
            }.start()
        }
    }
}
