package io.github.wifidating.huelle

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.view.Gravity
import android.view.ViewGroup
import android.webkit.GeolocationPermissions
import android.webkit.JavascriptInterface
import android.webkit.PermissionRequest
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.webkit.WebViewAssetLoader
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.File

/**
 * Hülle (PreRelease 0.0.1): zeigt die Funktionen aus dem Paket, das von GitHub geladen wurde.
 * Regeln: Die Hülle startet immer mit dem zuletzt geladenen Paket (auch ohne Netz). Updates nur mit deiner Bestätigung.
 * Seiten im Paket kommen nicht ins Netz: alles außer der eigenen Adresse wird blockiert.
 */
class MainActivity : Activity() {
    private val HOSTNAME = "appassets.androidplatform.net"
    private lateinit var web: WebView
    private lateinit var info: TextView
    private lateinit var btnUp: Button
    private val prefs by lazy { getSharedPreferences("huelle", Context.MODE_PRIVATE) }
    private val webDir by lazy { File(filesDir, "web") }
    private var camReq: PermissionRequest? = null
    private var geoCb: GeolocationPermissions.Callback? = null
    private var geoOrigin: String? = null
    private var fileCallback: ValueCallback<Array<Uri>>? = null
    private lateinit var funk: Funk
    private lateinit var flyer: Flyer
    private lateinit var btnFlyer: Button

    private var kanal: String get() = prefs.getString("kanal", "main")!!; set(v) { prefs.edit().putString("kanal", v).apply() }
    private var auto: Boolean get() = prefs.getBoolean("auto", true); set(v) { prefs.edit().putBoolean("auto", v).apply() }
    private var paketVersion: String get() = prefs.getString("paket", "–")!!; set(v) { prefs.edit().putString("paket", v).apply() }
    private var paketSig: String get() = prefs.getString("sig", "")!!; set(v) { prefs.edit().putString("sig", v).apply() }
    private val huelleVersion: String get() = try { packageManager.getPackageInfo(packageName, 0).versionName ?: "?" } catch (e: Exception) { "?" }

    inner class Bruecke {
        @JavascriptInterface fun info(): String = JSONObject().put("huelle", huelleVersion).put("paket", paketVersion).put("kanal", kanal).toString()
    }

    inner class FunkBruecke {
        @JavascriptInterface fun start() { runOnUiThread { if (!funk.start()) requestPermissions(funk.noetig() + (if (android.os.Build.VERSION.SDK_INT >= 33) arrayOf(Manifest.permission.POST_NOTIFICATIONS) else emptyArray()), 8) } }
        @JavascriptInterface fun stop() { runOnUiThread { funk.stop() } }
        @JavascriptInterface fun peers(): String = funk.peersJson()
        @JavascriptInterface fun status(): String = funk.statusJson()
        @JavascriptInterface fun verbinde(id: String) { runOnUiThread { funk.direkt.verbinde(id) } }
        @JavascriptInterface fun chat(): String = funk.direkt.statusJson()
        @JavascriptInterface fun senden(text: String): Boolean = funk.direkt.senden(text)
        @JavascriptInterface fun inbox(): String = funk.direkt.holeNachrichten()
        @JavascriptInterface fun trennen() { funk.direkt.trennen() }
        @JavascriptInterface fun spielSenden(j: String): Boolean = funk.direkt.sendeRoh(j)
        @JavascriptInterface fun spielInbox(): String = funk.direkt.holeSpiel()
    }

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        funk = (application as HuelleApp).funk
        flyer = (application as HuelleApp).flyer
        val d = resources.displayMetrics.density
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(Color.parseColor("#11143a")) }
        web = WebView(this)
        root.addView(web, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        val bar = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setBackgroundColor(Color.parseColor("#0c0f2d")); setPadding((10 * d).toInt(), (4 * d).toInt(), (6 * d).toInt(), (4 * d).toInt()) }
        info = TextView(this).apply { setTextColor(Color.parseColor("#a8aedb")); textSize = 12f }
        btnUp = Button(this).apply { text = "Update"; isAllCaps = false; setOnClickListener { suche(true) } }
        val btnSet = Button(this).apply { text = "⚙"; isAllCaps = false; setOnClickListener { einstellungen() } }
        btnFlyer = Button(this).apply { text = "📡"; isAllCaps = false; setOnClickListener { flyerUmschalten() } }
        bar.addView(info, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        bar.addView(btnUp); bar.addView(btnFlyer); bar.addView(btnSet)
        root.addView(bar)
        setContentView(root)
        root.setOnApplyWindowInsetsListener { v, ins -> v.setPadding(ins.systemWindowInsetLeft, ins.systemWindowInsetTop, ins.systemWindowInsetRight, ins.systemWindowInsetBottom); ins }

        baueWeb()
        zeigeInfo()
        web.loadUrl("https://$HOSTNAME/web/index.html")
        if (!prefs.getBoolean("ok_v1", false)) einwilligung() else if (auto) suche(false)
    }

    private fun zeigeInfo() { info.text = "Vorabversion ${huelleVersion} · Paket $paketVersion · Kanal $kanal" }

    private fun baueWeb() {
        val loader = WebViewAssetLoader.Builder().setDomain(HOSTNAME).addPathHandler("/web/", Pfad(webDir, this)).build()
        web.settings.apply { javaScriptEnabled = true; domStorageEnabled = true; allowFileAccess = false; allowContentAccess = false; mediaPlaybackRequiresUserGesture = false; setGeolocationEnabled(true) }
        web.addJavascriptInterface(Bruecke(), "Huelle")
        web.addJavascriptInterface(FunkBruecke(), "Funk")
        web.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(v: WebView, r: WebResourceRequest): WebResourceResponse =
                loader.shouldInterceptRequest(r.url) ?: WebResourceResponse("text/plain", "utf-8", 404, "Blocked", emptyMap(), ByteArrayInputStream(ByteArray(0)))
            override fun shouldOverrideUrlLoading(v: WebView, r: WebResourceRequest) = r.url.host != HOSTNAME   // fremde Adressen: nicht öffnen
        }
        web.webChromeClient = object : WebChromeClient() {
            override fun onPermissionRequest(r: PermissionRequest) {
                runOnUiThread {
                    if (r.origin.host != HOSTNAME || !r.resources.contains(PermissionRequest.RESOURCE_VIDEO_CAPTURE)) { r.deny(); return@runOnUiThread }
                    if (checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) r.grant(arrayOf(PermissionRequest.RESOURCE_VIDEO_CAPTURE))
                    else { camReq = r; requestPermissions(arrayOf(Manifest.permission.CAMERA), 7) }
                }
            }
            override fun onGeolocationPermissionsShowPrompt(origin: String, callback: GeolocationPermissions.Callback) {
                runOnUiThread {
                    if (Uri.parse(origin).host != HOSTNAME) { callback.invoke(origin, false, false); return@runOnUiThread }
                    if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED) callback.invoke(origin, true, false)
                    else { geoCb = callback; geoOrigin = origin; requestPermissions(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION), 11) }
                }
            }
            override fun onShowFileChooser(v: WebView, cb: ValueCallback<Array<Uri>>, params: FileChooserParams): Boolean {
                fileCallback?.onReceiveValue(null); fileCallback = cb
                val intent = Intent(Intent.ACTION_GET_CONTENT).apply {
                    type = "*/*"; addCategory(Intent.CATEGORY_OPENABLE)
                    if (params.mode == FileChooserParams.MODE_OPEN_MULTIPLE) putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
                }
                return try { startActivityForResult(Intent.createChooser(intent, "Datei wählen"), 9); true }
                catch (e: Exception) { fileCallback = null; false }
            }
        }
    }

    override fun onActivityResult(rc: Int, result: Int, data: Intent?) {
        super.onActivityResult(rc, result, data)
        if (rc != 9) return
        val cb = fileCallback ?: return; fileCallback = null
        if (result != Activity.RESULT_OK || data == null) { cb.onReceiveValue(null); return }
        val uris = mutableListOf<Uri>()
        data.clipData?.let { cd -> for (i in 0 until cd.itemCount) uris.add(cd.getItemAt(i).uri) }
        if (uris.isEmpty()) data.data?.let { uris.add(it) }
        cb.onReceiveValue(if (uris.isEmpty()) null else uris.toTypedArray())
    }

    override fun onRequestPermissionsResult(rc: Int, p: Array<out String>, g: IntArray) {
        if (rc == 8) { if (!funk.start()) { funk.gewollt = false; funk.zustand = "erlaubnis" }; return }
        if (rc == 10) {
            if (flyer.start() && flyer.zustand == "laeuft") { FlyerDienst.an(this); flyerDialog() }
            else Toast.makeText(this, "Server-Modus nicht möglich: ${flyer.meldung.ifEmpty { "Erlaubnis fehlt." }}", Toast.LENGTH_LONG).show()
            return
        }
        if (rc == 11) {
            val cb = geoCb; val o = geoOrigin; geoCb = null; geoOrigin = null
            if (cb == null || o == null) return
            cb.invoke(o, g.isNotEmpty() && g[0] == PackageManager.PERMISSION_GRANTED, false)
            return
        }
        val r = camReq; camReq = null; if (r == null) return
        if (g.isNotEmpty() && g[0] == PackageManager.PERMISSION_GRANTED) r.grant(arrayOf(PermissionRequest.RESOURCE_VIDEO_CAPTURE)) else r.deny()
    }

    private fun flyerUmschalten() {
        if (flyer.zustand == "laeuft") {
            flyer.stop(); FlyerDienst.aus(this)
            Toast.makeText(this, "Server-Modus beendet.", Toast.LENGTH_SHORT).show()
            return
        }
        if (!flyer.start()) { requestPermissions(flyer.noetig(), 10); return }
        if (flyer.zustand == "laeuft") { FlyerDienst.an(this); flyerDialog() }
        else Toast.makeText(this, "Server-Modus nicht möglich: ${flyer.meldung}", Toast.LENGTH_LONG).show()
    }

    private fun flyerDialog() {
        AlertDialog.Builder(this).setTitle("WiFilo-Zone läuft")
            .setMessage("Leute ohne die App finden dich jetzt in der WLAN-Liste als:\n\n" +
                "${Flyer.SSID}\n\n" +
                "Verbinden, dann im Browser öffnen:\nhttp://192.168.49.1:${Flyer.PORT}\n\n" +
                "Dort gibt's die Flyer-Seite und den App-Download. Zum Beenden: 📡 nochmal tippen, oder über die Benachrichtigung.")
            .setPositiveButton("OK", null).show()
    }

    private fun einwilligung() {
        AlertDialog.Builder(this).setTitle("Vorabversion").setCancelable(false)
            .setMessage("Das ist eine Testhülle. Die Funktionen kommen als Dateien von GitHub (Adresse: $HOST_TXT) und laufen danach lokal.\n\n" +
                "• Internet nutzt nur die Update-Suche. Gesendet wird nichts über dich: keine Kennung, kein Konto.\n" +
                "• Neue Versionen werden nie ohne deine Bestätigung installiert.\n" +
                "• Ohne Netz startet die App mit dem zuletzt geladenen Paket.\n" +
                "• Die Seiten in der Hülle können selbst nichts ins Netz senden.\n\n" +
                "Beim Start nach Updates suchen?")
            .setPositiveButton("Ja, suchen") { _, _ -> prefs.edit().putBoolean("ok_v1", true).apply(); auto = true; suche(false) }
            .setNegativeButton("Nur auf Knopfdruck") { _, _ -> prefs.edit().putBoolean("ok_v1", true).apply(); auto = false }
            .show()
    }
    private val HOST_TXT = Updater.HOST

    private fun suche(laut: Boolean) {
        btnUp.isEnabled = false
        Thread {
            try {
                val m = Updater.fetchManifest(kanal)
                runOnUiThread {
                    btnUp.isEnabled = true
                    if (m.sig == paketSig && webDir.exists()) { if (laut) Toast.makeText(this, "Alles aktuell (${m.version})", Toast.LENGTH_SHORT).show() }
                    else AlertDialog.Builder(this).setTitle("Neues Paket ${m.version}")
                        .setMessage("Stand ${m.stand}\n${m.notiz}\n\n${m.files.size} Dateien, ${m.files.sumOf { it.n } / 1024} KB. Jetzt laden?")
                        .setPositiveButton("Laden") { _, _ -> installiere(m) }.setNegativeButton("Später", null).show()
                }
            } catch (e: Exception) {
                runOnUiThread { btnUp.isEnabled = true; if (laut) Toast.makeText(this, "Update-Suche nicht möglich: ${e.message}", Toast.LENGTH_LONG).show() }
            }
        }.start()
    }

    private fun installiere(m: Updater.Manifest) {
        btnUp.isEnabled = false; info.text = "Lade Paket …"
        Thread {
            try {
                Updater.install(kanal, m, webDir, File(filesDir, "web.tmp"), File(filesDir, "web.old"))
                paketVersion = m.version; paketSig = m.sig
                runOnUiThread { btnUp.isEnabled = true; zeigeInfo(); web.loadUrl("https://$HOSTNAME/web/index.html"); Toast.makeText(this, "Paket ${m.version} geladen", Toast.LENGTH_SHORT).show() }
            } catch (e: Exception) {
                runOnUiThread { btnUp.isEnabled = true; zeigeInfo(); Toast.makeText(this, "Laden fehlgeschlagen: ${e.message}. Altes Paket bleibt.", Toast.LENGTH_LONG).show() }
            }
        }.start()
    }

    private fun einstellungen() {
        val d = resources.displayMetrics.density
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding((20 * d).toInt(), (10 * d).toInt(), (20 * d).toInt(), 0) }
        val ed = EditText(this).apply { setText(kanal); hint = "Kanal (Branch im Labor-Repo), z. B. main"; setSingleLine() }
        val cb = CheckBox(this).apply { text = "Beim Start nach Updates suchen"; isChecked = auto }
        val tx = TextView(this).apply { textSize = 13f; text = "Kanal = Branch im Repo WiFilo/labor. „main“ ist der Normalfall. Ein anderer Branch lädt Testversionen, ohne dass gemergt sein muss." }
        box.addView(TextView(this).apply { text = "Kanal" }); box.addView(ed); box.addView(cb); box.addView(tx)
        AlertDialog.Builder(this).setTitle("Einstellungen").setView(box)
            .setPositiveButton("Speichern") { _, _ ->
                val k = ed.text.toString().trim()
                if (Updater.refOk(k)) { if (k != kanal) { kanal = k; paketSig = "" }; auto = cb.isChecked; zeigeInfo() } else Toast.makeText(this, "Kanal ungültig", Toast.LENGTH_LONG).show()
            }.setNegativeButton("Abbrechen", null).show()
    }

    override fun onStart() { super.onStart(); if (funk.gewollt && funk.zustand != "laeuft") funk.start() }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (web.canGoBack()) { web.goBack(); return }
        // Die Labor-Seite navigiert nur per JS (kein pushState), WebView-Historie ist daher meist leer.
        // laborBack() (phone.js) macht, wenn möglich, selbst einen Schritt zurück; sonst normales Verhalten (App verlassen).
        web.evaluateJavascript("(typeof laborBack === 'function') ? laborBack() : false") { res ->
            if (res != "true") { @Suppress("DEPRECATION") super.onBackPressed() }
        }
    }
}
