package com.namazvakti

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.pm.PackageManager
import android.location.Geocoder
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.webkit.JavascriptInterface
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import org.json.JSONArray
import org.json.JSONObject

class MainActivity : Activity() {
    private lateinit var web: WebView
    private var pendingId = -1
    private val reqLocation = 77

    // Sayfaya sonuç gönderir
    private fun reply(id: Int, text: String) {
        val js = "window.nvCb(" + id + "," + JSONObject.quote(text) + ")"
        runOnUiThread { web.evaluateJavascript(js, null) }
    }

    // namazvakti.com'dan metin çeker. limit > 0 ise sadece baştaki kısmı okur.
    private fun fetch(url: String, limit: Int): String {
        var out = ""
        try {
            if (url.startsWith("https://www.namazvakti.com/")) {
                val c = URL(url).openConnection() as HttpURLConnection
                c.connectTimeout = 10000
                c.readTimeout = 20000
                c.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 Chrome/120 Mobile Safari/537.36")
                val r = c.inputStream.bufferedReader(Charsets.UTF_8)
                val sb = StringBuilder()
                val buf = CharArray(4096)
                while (true) {
                    val n = r.read(buf)
                    if (n < 0) break
                    sb.append(buf, 0, n)
                    if (limit > 0 && sb.length >= limit) break
                }
                c.disconnect()
                out = sb.toString()
            }
        } catch (e: Exception) {
            out = ""
        }
        return out
    }

    inner class Bridge {
        @JavascriptInterface
        fun get(id: Int, url: String) {
            Thread { reply(id, fetch(url, 0)) }.start()
        }

        // Sadece baştaki birkaç KB'ı okur (yer koordinatı için yeterli)
        @JavascriptInterface
        fun peek(id: Int, url: String) {
            Thread { reply(id, fetch(url, 4000)) }.start()
        }

        @JavascriptInterface
        fun locate(id: Int) {
            runOnUiThread { startLocate(id) }
        }
    }

    private fun startLocate(id: Int) {
        if (Build.VERSION.SDK_INT >= 23 &&
            checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) != PackageManager.PERMISSION_GRANTED
        ) {
            pendingId = id
            requestPermissions(
                arrayOf(Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.ACCESS_FINE_LOCATION),
                reqLocation
            )
            return
        }
        getLocation(id)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == reqLocation && pendingId >= 0) {
            val id = pendingId
            pendingId = -1
            if (grantResults.any { it == PackageManager.PERMISSION_GRANTED }) {
                getLocation(id)
            } else {
                reply(id, "{\"ok\":false,\"err\":\"izin\"}")
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun getLocation(id: Int) {
        val lm = getSystemService(Context.LOCATION_SERVICE) as LocationManager
        val enabled = try { lm.getProviders(true) } catch (e: Exception) { emptyList<String>() }
        val usable = enabled.filter { it != LocationManager.PASSIVE_PROVIDER }
        if (usable.isEmpty()) {
            reply(id, "{\"ok\":false,\"err\":\"kapali\"}")
            return
        }
        var best: Location? = null
        for (p in enabled) {
            try {
                val l = lm.getLastKnownLocation(p)
                val b = best
                if (l != null && (b == null || l.time > b.time)) best = l
            } catch (e: Exception) {
            }
        }
        val found = best
        // Son konum 30 dakikadan yeniyse onu kullan
        if (found != null && System.currentTimeMillis() - found.time < 30 * 60 * 1000) {
            resolve(id, found)
            return
        }
        val done = AtomicBoolean(false)
        val listeners = ArrayList<LocationListener>()
        val stop = {
            for (l in listeners) {
                try { lm.removeUpdates(l) } catch (e: Exception) { }
            }
        }
        for (p in usable) {
            val l = object : LocationListener {
                override fun onLocationChanged(location: Location) {
                    stop()
                    if (done.compareAndSet(false, true)) resolve(id, location)
                }

                override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}
                override fun onProviderEnabled(provider: String) {}
                override fun onProviderDisabled(provider: String) {}
            }
            try {
                lm.requestLocationUpdates(p, 0L, 0f, l, Looper.getMainLooper())
                listeners.add(l)
            } catch (e: Exception) {
            }
        }
        if (listeners.isEmpty()) {
            if (found != null) resolve(id, found) else reply(id, "{\"ok\":false,\"err\":\"yok\"}")
            return
        }
        Handler(Looper.getMainLooper()).postDelayed({
            stop()
            if (done.compareAndSet(false, true)) {
                if (found != null) resolve(id, found) else reply(id, "{\"ok\":false,\"err\":\"yok\"}")
            }
        }, 25000)
    }

    // Konum çevresindeki mahalle / ilçe adlarını toplar (yaklaşık 5 km çevre)
    private fun resolve(id: Int, loc: Location) {
        Thread {
            val o = JSONObject()
            o.put("ok", true)
            o.put("lat", loc.latitude)
            o.put("lon", loc.longitude)
            val names = LinkedHashSet<String>()
            var il = ""
            var ilce = ""
            try {
                if (Geocoder.isPresent()) {
                    val g = Geocoder(this, Locale("tr", "TR"))
                    val dl = doubleArrayOf(0.0, 0.04, -0.04)
                    val dn = doubleArrayOf(0.0, 0.05, -0.05)
                    for (a in dl) {
                        for (b in dn) {
                            try {
                                val list = g.getFromLocation(loc.latitude + a, loc.longitude + b, 2)
                                if (list != null) {
                                    for (x in list) {
                                        if (a == 0.0 && b == 0.0 && il.isEmpty()) {
                                            il = x.adminArea ?: ""
                                            ilce = x.subAdminArea ?: x.locality ?: ""
                                        }
                                        for (n in listOf(x.subLocality, x.subAdminArea, x.locality)) {
                                            if (!n.isNullOrBlank()) names.add(n)
                                        }
                                    }
                                }
                            } catch (e: Exception) {
                            }
                        }
                    }
                }
            } catch (e: Exception) {
            }
            o.put("il", il)
            o.put("ilce", ilce)
            o.put("names", JSONArray(names.toList()))
            reply(id, o.toString())
        }.start()
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        web = WebView(this)
        web.setBackgroundColor(0xFF050B20.toInt())
        web.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            allowFileAccess = true
            cacheMode = WebSettings.LOAD_DEFAULT
        }
        web.addJavascriptInterface(Bridge(), "Native")
        web.webViewClient = WebViewClient()
        setContentView(web)
        if (savedInstanceState == null) web.loadUrl("file:///android_asset/index.html")
        else web.restoreState(savedInstanceState)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        web.saveState(outState)
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (web.canGoBack()) web.goBack() else super.onBackPressed()
    }
}
