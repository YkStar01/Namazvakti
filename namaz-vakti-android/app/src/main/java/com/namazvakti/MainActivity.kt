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

    inner class Bridge {
        // namazvakti.com'dan sayfa/veri çeker
        @JavascriptInterface
        fun get(id: Int, url: String) {
            Thread {
                var out = ""
                try {
                    if (url.startsWith("https://www.namazvakti.com/")) {
                        val c = URL(url).openConnection() as HttpURLConnection
                        c.connectTimeout = 10000
                        c.readTimeout = 20000
                        c.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 Chrome/120 Mobile Safari/537.36")
                        out = c.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
                        c.disconnect()
                    }
                } catch (e: Exception) {
                    out = ""
                }
                reply(id, out)
            }.start()
        }

        // Telefonun konumunu ve ilçe/il adını bulur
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
        val providers = try { lm.getProviders(true) } catch (e: Exception) { emptyList<String>() }
        if (providers.isEmpty()) {
            reply(id, "{\"ok\":false,\"err\":\"kapali\"}")
            return
        }
        var best: Location? = null
        for (p in providers) {
            try {
                val l = lm.getLastKnownLocation(p)
                val b = best
                if (l != null && (b == null || l.time > b.time)) best = l
            } catch (e: Exception) {
            }
        }
        val found = best
        if (found != null) {
            resolve(id, found)
            return
        }
        val done = AtomicBoolean(false)
        val prov = if (providers.contains(LocationManager.NETWORK_PROVIDER)) LocationManager.NETWORK_PROVIDER else providers[0]
        val listener = object : LocationListener {
            override fun onLocationChanged(location: Location) {
                lm.removeUpdates(this)
                if (done.compareAndSet(false, true)) resolve(id, location)
            }

            override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}
            override fun onProviderEnabled(provider: String) {}
            override fun onProviderDisabled(provider: String) {}
        }
        try {
            lm.requestLocationUpdates(prov, 0L, 0f, listener, Looper.getMainLooper())
        } catch (e: Exception) {
            reply(id, "{\"ok\":false,\"err\":\"yok\"}")
            return
        }
        Handler(Looper.getMainLooper()).postDelayed({
            lm.removeUpdates(listener)
            if (done.compareAndSet(false, true)) reply(id, "{\"ok\":false,\"err\":\"yok\"}")
        }, 20000)
    }

    private fun resolve(id: Int, loc: Location) {
        Thread {
            val o = JSONObject()
            o.put("ok", true)
            o.put("lat", loc.latitude)
            o.put("lon", loc.longitude)
            try {
                if (Geocoder.isPresent()) {
                    val list = Geocoder(this, Locale("tr", "TR")).getFromLocation(loc.latitude, loc.longitude, 1)
                    if (list != null && list.isNotEmpty()) {
                        val a = list[0]
                        o.put("il", a.adminArea ?: "")
                        o.put("ilce", a.subAdminArea ?: a.locality ?: "")
                    }
                }
            } catch (e: Exception) {
            }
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
