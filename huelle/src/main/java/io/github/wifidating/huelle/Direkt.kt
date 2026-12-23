package io.github.wifidating.huelle

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.wifi.WpsInfo
import android.net.wifi.p2p.WifiP2pConfig
import android.net.wifi.p2p.WifiP2pInfo
import android.net.wifi.p2p.WifiP2pManager
import android.net.wifi.p2p.nsd.WifiP2pDnsSdServiceInfo
import android.net.wifi.p2p.nsd.WifiP2pDnsSdServiceRequest
import android.os.Build
import android.os.Handler
import android.os.Looper
import org.json.JSONArray
import org.json.JSONObject
import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.Executors

/**
 * Funk, Etappe 2: Chat über Wi-Fi Direct.
 * Die App meldet sich per Wi-Fi-Direct-Dienst "_wifidating._tcp" mit ihrer Zufallskennung an (gleiche Kennung wie im BLE-Radar),
 * so ordnet sie ein Radar-Gegenüber seinem Wi-Fi-Direct-Gerät zu. Verbinden: Einladung, der andere bestätigt im Android-Dialog.
 * Chat: eine TCP-Verbindung (Gruppenbesitzer = Server), Nachrichten als kurze JSON-Zeilen. Nichts verlässt das lokale Funknetz.
 */
class Direkt(private val act: Context) {
    companion object { const val PORT = 8988; const val DIENST = "_wifidating._tcp"; const val MAX_TEXT = 500 }

    private val p2p = act.getSystemService(Context.WIFI_P2P_SERVICE) as? WifiP2pManager
    private var ch: WifiP2pManager.Channel? = null
    private val h = Handler(Looper.getMainLooper())
    private val io = Executors.newSingleThreadExecutor()
    private val adressen = HashMap<String, String>()          // Kennung -> Wi-Fi-Direct-Adresse (bleibt im Gerät, nie nach außen)
    private val inbox = ArrayList<JSONObject>()
    private val spiel = ArrayList<String>()
    @Volatile private var meineId = ""
    @Volatile private var aktiv = false
    @Volatile private var sock: Socket? = null
    @Volatile private var ss: ServerSocket? = null
    @Volatile private var out: DataOutputStream? = null
    @Volatile var zustand = "aus"          // aus, bereit, verbinde, verbunden, fehler
    @Volatile var mit = ""
    @Volatile var meldung = ""
    private var gestartet = false

    fun gefunden(id: String) = synchronized(adressen) { adressen.containsKey(id) }
    fun verfuegbar() = p2p != null

    private val rx = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            val p = p2p ?: return; val chn = ch ?: return
            when (i.action) {
                WifiP2pManager.WIFI_P2P_CONNECTION_CHANGED_ACTION -> try {
                    p.requestConnectionInfo(chn) { info ->
                        if (info != null && info.groupFormed) { if (sock == null && zustand != "verbunden") sockets(info) }
                        else if (zustand == "verbunden" || zustand == "verbinde") ende("Verbindung beendet.")
                    }
                } catch (e: SecurityException) { }
            }
        }
    }

    private val tick = object : Runnable { override fun run() { if (aktiv) { suche(); h.postDelayed(this, 20000) } } }

    fun start(id: String) {
        val p = p2p ?: run { meldung = "Kein Wi-Fi Direct auf diesem Gerät."; return }
        if (aktiv) return
        meineId = id; aktiv = true
        try {
            ch = p.initialize(act, Looper.getMainLooper(), null)
            val f = IntentFilter().apply { addAction(WifiP2pManager.WIFI_P2P_CONNECTION_CHANGED_ACTION) }
            if (Build.VERSION.SDK_INT >= 33) act.registerReceiver(rx, f, Context.RECEIVER_NOT_EXPORTED) else act.registerReceiver(rx, f)
            gestartet = true
            val chn = ch!!
            val info = WifiP2pDnsSdServiceInfo.newInstance(id, DIENST, mapOf("v" to "1"))
            p.clearLocalServices(chn, null)
            p.addLocalService(chn, info, null)
            p.setDnsSdResponseListeners(chn,
                WifiP2pManager.DnsSdServiceResponseListener { inst, typ, dev ->
                    if (typ.startsWith(DIENST) && inst != meineId) synchronized(adressen) { adressen[inst.lowercase()] = dev.deviceAddress }
                },
                WifiP2pManager.DnsSdTxtRecordListener { _, _, _ -> })
            p.clearServiceRequests(chn, null)
            p.addServiceRequest(chn, WifiP2pDnsSdServiceRequest.newInstance(), null)
            if (zustand == "aus") zustand = "bereit"
            tick.run()
        } catch (e: SecurityException) { meldung = "Erlaubnis für Wi-Fi Direct fehlt." }
        catch (e: Exception) { meldung = e.message ?: "Fehler" }
    }

    private fun suche() {
        val p = p2p ?: return; val chn = ch ?: return
        try { p.discoverPeers(chn, null); p.discoverServices(chn, null) } catch (e: SecurityException) { }
    }

    fun stop() {
        aktiv = false; h.removeCallbacks(tick)
        schliesse(); val p = p2p; val chn = ch
        try { if (p != null && chn != null) { p.removeGroup(chn, null); p.clearLocalServices(chn, null); p.clearServiceRequests(chn, null); p.stopPeerDiscovery(chn, null) } } catch (e: Exception) { }
        if (gestartet) try { act.unregisterReceiver(rx) } catch (e: Exception) { }
        gestartet = false; ch = null; synchronized(adressen) { adressen.clear() }
        zustand = "aus"; mit = ""
    }

    fun verbinde(id: String) {
        val p = p2p; val chn = ch
        if (p == null || chn == null || !aktiv) { meldung = "Radar zuerst starten."; return }
        if (zustand == "verbinde" || zustand == "verbunden") return
        val adr = synchronized(adressen) { adressen[id.lowercase()] }
        if (adr == null) {
            // Noch nicht per Wi-Fi Direct gefunden: sofort neu suchen (statt bis zu 20s auf den nächsten Tick zu warten)
            // und kurz danach automatisch einen Versuch nachholen, falls die Adresse inzwischen da ist.
            suche()
            meldung = "Dieses Handy ist per Wi-Fi Direct noch nicht gefunden. Kurz warten und nochmal."
            h.postDelayed({
                if (zustand != "verbinde" && zustand != "verbunden") {
                    val adr2 = synchronized(adressen) { adressen[id.lowercase()] }
                    if (adr2 != null) verbinde(id)
                }
            }, 4000)
            return
        }
        val cfg = WifiP2pConfig().apply { deviceAddress = adr; wps.setup = WpsInfo.PBC; groupOwnerIntent = 0 }
        zustand = "verbinde"; mit = id; meldung = "Einladung gesendet. Die andere Person muss bestätigen."
        try {
            p.connect(chn, cfg, object : WifiP2pManager.ActionListener {
                override fun onSuccess() { }
                override fun onFailure(code: Int) { if (zustand == "verbinde") { zustand = "bereit"; mit = ""; meldung = "Verbinden fehlgeschlagen (Code $code)." } }
            })
        } catch (e: SecurityException) { zustand = "bereit"; meldung = "Erlaubnis fehlt." }
        // Wenn niemand bestätigt: nach 60 s aufgeben
        h.postDelayed({ if (zustand == "verbinde" && sock == null) { zustand = "bereit"; mit = ""; meldung = "Keine Antwort."; try { p.cancelConnect(chn, null) } catch (e: Exception) { } } }, 60000)
    }

    private fun sockets(info: WifiP2pInfo) {
        zustand = "verbinde"
        Thread {
            try {
                val s: Socket
                if (info.isGroupOwner) {
                    val srv = ServerSocket(PORT); ss = srv; srv.soTimeout = 45000
                    s = srv.accept(); srv.close(); ss = null
                } else {
                    val host = info.groupOwnerAddress.hostAddress; var sk: Socket? = null; var n = 0
                    while (sk == null && n < 15 && aktiv) { try { val t = Socket(); t.connect(InetSocketAddress(host, PORT), 2000); sk = t } catch (e: Exception) { n++; Thread.sleep(800) } }
                    s = sk ?: throw RuntimeException("Gegenstelle nicht erreichbar")
                }
                s.tcpNoDelay = true; sock = s
                val o = DataOutputStream(s.getOutputStream()); out = o
                synchronized(o) { o.writeUTF(JSONObject().put("t", "hi").put("id", meineId).toString()); o.flush() }
                zustand = "verbunden"; meldung = ""
                val inp = DataInputStream(s.getInputStream())
                while (true) {
                    val m = JSONObject(inp.readUTF())
                    when (m.optString("t")) {
                        "hi" -> mit = m.optString("id")
                        "msg" -> synchronized(inbox) { inbox.add(JSONObject().put("von", mit).put("text", m.optString("text").take(MAX_TEXT)).put("ts", System.currentTimeMillis())) }
                        "g" -> synchronized(spiel) { spiel.add(m.optString("d")); if (spiel.size > 600) spiel.removeAt(0) }
                        "bye" -> break
                    }
                }
                ende("Die andere Person hat getrennt.")
            } catch (e: Exception) { if (zustand != "aus" && zustand != "bereit") ende(if (sock == null) "Verbindung nicht zustande gekommen: ${e.message}" else "Verbindung weg.") }
        }.start()
    }

    fun senden(text: String): Boolean {
        val o = out ?: return false; val t = text.trim().take(MAX_TEXT); if (t.isEmpty()) return false
        io.execute { try { synchronized(o) { o.writeUTF(JSONObject().put("t", "msg").put("text", t).toString()); o.flush() } } catch (e: Exception) { ende("Senden fehlgeschlagen.") } }
        return true
    }

    /** Faden-Spiel (und später mehr): rohe Nachrichten als Text, die Web-Seite versteht sie. */
    fun sendeRoh(json: String): Boolean {
        val o = out ?: return false
        io.execute { try { synchronized(o) { o.writeUTF(JSONObject().put("t", "g").put("d", json).toString()); o.flush() } } catch (e: Exception) { ende("Senden fehlgeschlagen.") } }
        return true
    }
    fun holeSpiel(): String { val a = JSONArray(); synchronized(spiel) { spiel.forEach { a.put(it) }; spiel.clear() }; return a.toString() }

    fun trennen() { io.execute { try { out?.let { synchronized(it) { it.writeUTF("{\"t\":\"bye\"}"); it.flush() } } } catch (e: Exception) { } ; ende("Getrennt.") } }

    private fun schliesse() { try { sock?.close() } catch (e: Exception) { }; try { ss?.close() } catch (e: Exception) { }; sock = null; ss = null; out = null }

    private fun ende(grund: String) {
        schliesse(); mit = ""; meldung = grund; zustand = if (aktiv) "bereit" else "aus"
        val p = p2p; val chn = ch; try { if (p != null && chn != null) p.removeGroup(chn, null) } catch (e: Exception) { }
    }

    fun holeNachrichten(): String { val a = JSONArray(); synchronized(inbox) { inbox.forEach { a.put(it) }; inbox.clear() }; return a.toString() }
    fun statusJson(): String = JSONObject().put("zustand", zustand).put("mit", mit).put("meldung", meldung).put("verfuegbar", verfuegbar()).toString()
}
