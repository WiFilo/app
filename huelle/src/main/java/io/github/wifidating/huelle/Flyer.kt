package io.github.wifidating.huelle

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.net.wifi.WpsInfo
import android.net.wifi.p2p.WifiP2pConfig
import android.net.wifi.p2p.WifiP2pManager
import android.os.Build
import fi.iki.elonen.NanoHTTPD
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.io.IOException

/**
 * Server-Modus: macht aus diesem Handy eine offene WiFilo-Zone für Leute OHNE die App.
 * Erstellt eine feste Wi-Fi-Direct-Gruppe (Name enthält das Passwort, siehe unten) und einen
 * kleinen lokalen HTTP-Server, der die Flyer-Seite und die eigene, gerade installierte APK ausliefert.
 * Liefert immer die eigene laufende Version aus (sourceDir) – kein Asset, das veraltet sein könnte.
 * Unabhängig vom Radar (Funk): beide nutzen Wi-Fi Direct, aber nicht gleichzeitig (ein Gerät kann nur
 * in einer Gruppe/Rolle gleichzeitig sein) – daher ist der Server-Modus ein eigener Schalter.
 */
class Flyer(private val act: Context) {
    companion object {
        const val PORT = 8080
        const val PASS = "wifilo123"
        // Wi-Fi Direct zwingt zu einem Namen, der mit "DIRECT-xy" beginnt (xy = 2 Pflichtzeichen).
        // Das Passwort steckt direkt im Namen, weil Android in der normalen WLAN-Liste nur den
        // Namen zeigt, keine Zusatznachricht einer App.
        const val SSID = "DIRECT-FL-WiFilo-PW-$PASS"
    }

    private val p2p = act.getSystemService(Context.WIFI_P2P_SERVICE) as? WifiP2pManager
    private var ch: WifiP2pManager.Channel? = null
    private var server: Server? = null
    @Volatile var zustand = "aus"      // aus, laeuft, fehler
    @Volatile var meldung = ""
    @Volatile var hits: Int = 0
        private set
    @Volatile var apkDownloads: Int = 0
        private set

    fun verfuegbar() = p2p != null

    fun noetig(): Array<String> = if (Build.VERSION.SDK_INT >= 33) arrayOf(Manifest.permission.NEARBY_WIFI_DEVICES) else arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)
    private fun erlaubt() = noetig().all { act.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }

    /** false = Erlaubnis fehlt, Aufrufer fragt nach und ruft erneut. */
    @SuppressLint("MissingPermission")
    fun start(): Boolean {
        val p = p2p ?: run { meldung = "Kein Wi-Fi Direct auf diesem Gerät."; zustand = "fehler"; return true }
        if (!erlaubt()) { zustand = "erlaubnis"; return false }
        if (zustand == "laeuft") return true
        try {
            ch = p.initialize(act, act.mainLooper, null)
            val chn = ch ?: run { meldung = "Kanal nicht bereit."; zustand = "fehler"; return false }
            val cfg = if (Build.VERSION.SDK_INT >= 29) {
                WifiP2pConfig.Builder().setNetworkName(SSID).setPassphrase(PASS).build()
            } else {
                WifiP2pConfig().apply {
                    try {
                        WifiP2pConfig::class.java.getField("networkName").set(this, SSID)
                        WifiP2pConfig::class.java.getField("passphrase").set(this, PASS)
                    } catch (e: Exception) { }
                }
            }
            cfg.wps.setup = WpsInfo.PBC
            // Erst alte Gruppe (vom Radar/Chat oder einem vorigen Lauf) lösen, dann neu erstellen.
            p.removeGroup(chn, object : WifiP2pManager.ActionListener {
                override fun onSuccess() = erstelleGruppe(p, chn, cfg)
                override fun onFailure(reason: Int) = erstelleGruppe(p, chn, cfg)
            })
            hits = 0; apkDownloads = 0
            server = Server().also { it.start(NanoHTTPD.SOCKET_READ_TIMEOUT, false) }
            zustand = "laeuft"; meldung = ""
            return true
        } catch (e: SecurityException) { zustand = "erlaubnis"; return false }
        catch (e: IOException) { meldung = "Port $PORT belegt."; zustand = "fehler"; return true }
        catch (e: Exception) { meldung = e.message ?: "Fehler"; zustand = "fehler"; return true }
    }

    private fun erstelleGruppe(p: WifiP2pManager, chn: WifiP2pManager.Channel, cfg: WifiP2pConfig) {
        try {
            p.createGroup(chn, cfg, object : WifiP2pManager.ActionListener {
                override fun onSuccess() { }
                override fun onFailure(reason: Int) { meldung = "Gruppe fehlgeschlagen (Code $reason)." }
            })
        } catch (e: SecurityException) { meldung = "Erlaubnis fehlt." }
    }

    fun stop() {
        zustand = "aus"
        try { server?.stop() } catch (e: Exception) { }
        server = null
        val p = p2p; val chn = ch
        try { if (p != null && chn != null) p.removeGroup(chn, null) } catch (e: Exception) { }
        ch = null
    }

    fun statusJson(): String = JSONObject()
        .put("zustand", zustand).put("meldung", meldung)
        .put("ssid", SSID).put("pass", PASS).put("port", PORT)
        .put("hits", hits).put("apkDownloads", apkDownloads).toString()

    private inner class Server : NanoHTTPD(PORT) {
        override fun serve(session: IHTTPSession): Response {
            val uri = session.uri.removePrefix("/").ifEmpty { "flyer.html" }
            if (uri == "flyer.html") hits++
            if (uri == "app.apk") apkDownloads++
            return try {
                if (uri == "app.apk") {
                    // Immer die gerade installierte, laufende APK – kein Asset, das veraltet sein könnte.
                    val src = File(act.packageManager.getApplicationInfo(act.packageName, 0).sourceDir)
                    val resp = newFixedLengthResponse(Response.Status.OK, "application/vnd.android.package-archive", FileInputStream(src), src.length())
                    resp.addHeader("Content-Disposition", "attachment; filename=\"WiFilo-Vorab.apk\"")
                    resp.addHeader("Cache-Control", "no-store, no-cache, must-revalidate")
                    resp.addHeader("Pragma", "no-cache")
                    resp
                } else {
                    val mime = when {
                        uri.endsWith(".html") -> "text/html; charset=utf-8"
                        uri.endsWith(".css")  -> "text/css"
                        uri.endsWith(".svg")  -> "image/svg+xml"
                        uri.endsWith(".png")  -> "image/png"
                        uri.endsWith(".jpg") || uri.endsWith(".jpeg") -> "image/jpeg"
                        else -> "application/octet-stream"
                    }
                    if (uri.endsWith(".html")) {
                        var content = act.assets.open(uri).use { it.readBytes().toString(Charsets.UTF_8) }
                        content = content.replace("{{SSID}}", SSID).replace("{{PASSWORT}}", PASS)
                        newFixedLengthResponse(Response.Status.OK, mime, content)
                    } else {
                        val bytes = act.assets.open(uri).use { it.readBytes() }
                        newFixedLengthResponse(Response.Status.OK, mime, bytes.inputStream(), bytes.size.toLong())
                    }
                }
            } catch (e: IOException) {
                newFixedLengthResponse(Response.Status.NOT_FOUND, "text/plain", "404 – Nicht gefunden")
            }
        }
    }
}
