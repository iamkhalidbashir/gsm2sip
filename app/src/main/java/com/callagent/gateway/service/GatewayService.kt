package com.callagent.gateway.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.Uri
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.util.Log
import com.callagent.gateway.BuildConfig
import com.callagent.gateway.GatewayApp
import com.callagent.gateway.MainActivity
import com.callagent.gateway.R
import com.callagent.gateway.RootShell
import com.callagent.gateway.bridge.CallControlTransport
import com.callagent.gateway.bridge.CallOrchestrator
import com.callagent.gateway.bridge.DEFAULT_LINE_ID
import com.callagent.gateway.bridge.SipCallControl
import com.callagent.gateway.bridge.TransportMode
import com.callagent.gateway.bridge.TransportModeSelector
import com.callagent.gateway.bridge.createGatewayCallControl
import com.callagent.gateway.gsm.GsmCallManager
import com.callagent.gateway.net.StunClient
import com.callagent.gateway.sip.SipClient
import java.net.Inet4Address
import java.net.NetworkInterface
import kotlin.concurrent.thread

/**
 * Foreground service: keeps the call-control link (SIP registration, or the SayHi
 * Gateway WebSocket) up 24/7.
 *
 * Holds a WiFi lock and wake lock to prevent the device from
 * sleeping and dropping the SIP registration.
 */
class GatewayService : Service() {

    @Volatile private var callControl: CallControlTransport? = null
    @Volatile private var orchestrator: CallOrchestrator? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null

    /** Saved config for reconnect */
    private var cfgServer = ""
    private var cfgPort = 5060
    private var cfgUser = ""
    private var cfgPass = ""
    private var cfgMode = TransportMode.SIP
    private var cfgGatewayUrl = ""
    private var cfgGatewayToken = ""
    private var cfgLineId = DEFAULT_LINE_ID
    private var cfgLineNumber: String? = null
    private var currentLocalIp = ""

    /** Persistent warning shown in the notification and the UI status; "" when none. */
    @Volatile private var mobileDataWarning = ""

    // ── Call tracking ───────────────────────────────────
    private var onlineSince = 0L
    private var incomingCalls = 0
    private var incomingDurationSec = 0L
    private var outgoingCalls = 0
    private var outgoingDurationSec = 0L
    private var currentCallStart = 0L
    private var currentCallIncoming = true
    private var currentCallNumber = ""

    /** Serialises startGateway / reconnect / stop and discards superseded init threads. */
    private val initCoordinator = GatewayInitCoordinator()
    private val stopped: Boolean get() = initCoordinator.isStopped

    // ── Network change detection ────────────────────────
    private var networkCallback: ConnectivityManager.NetworkCallback? = null

    private fun registerNetworkCallback() {
        val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                Log.i(TAG, "Network available")
                refreshMobileDataWarning()
                checkNetworkChanged()
                // After any IP-change rebuild, so a nudge never hits the link being replaced.
                if (cfgMode == TransportMode.GATEWAY) callControl?.onNetworkAvailable()
            }
            override fun onLost(network: Network) {
                Log.i(TAG, "Network lost")
                refreshMobileDataWarning()
                // During an active GSM call, cellular data goes SUSPENDED which
                // fires onLost.  This is normal Android behavior — do NOT tear
                // down the bridge.  WiFi still carries SIP/RTP traffic.
                val busy = orchestrator?.bridgeState?.let {
                    it != CallOrchestrator.BridgeState.IDLE
                } ?: false
                if (busy) {
                    Log.i(TAG, "Skipping reconnect — call in progress (${orchestrator?.bridgeState})")
                    broadcastLog("Network lost (ignored — call active)")
                    return
                }
                if (cfgMode == TransportMode.GATEWAY && callControl?.isReady == true) {
                    // e.g. mobile data dropped while Wi-Fi still carries the control socket
                    broadcastLog("Network lost (gateway control link still up)")
                    return
                }
                broadcastLog("Network lost, reconnecting...")
                broadcastStatus("ERROR", "Network lost")
                updateNotification(NotifState.ERROR, "Offline")
                // Gateway: the control connection backs off and reconnects by itself; the
                // service only rebuilds it when the local IP changes (checkNetworkChanged).
                if (cfgMode != TransportMode.GATEWAY) reconnect()
            }
            override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                refreshMobileDataWarning()
                checkNetworkChanged()
            }
        }
        val request = NetworkRequest.Builder()
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .build()
        cm.registerNetworkCallback(request, cb)
        networkCallback = cb
    }

    private fun unregisterNetworkCallback() {
        networkCallback?.let {
            try {
                val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
                cm.unregisterNetworkCallback(it)
            } catch (_: Exception) {}
        }
        networkCallback = null
    }

    private fun checkNetworkChanged() {
        // Skip if no prior IP (first start handles its own init)
        if (currentLocalIp.isEmpty()) return
        if (!hasConfig()) return
        // During an active call, skip network checks — cellular SUSPENDED
        // is normal and WiFi handles SIP/RTP traffic.
        val busy = orchestrator?.bridgeState?.let {
            it != CallOrchestrator.BridgeState.IDLE
        } ?: false
        if (busy) return
        val newIp = getLocalIp()
        if (newIp == "0.0.0.0") return
        val ipChanged = newIp != currentLocalIp
        // Gateway mode: the client reconnects by itself; only an IP change rebuilds it.
        val notRegistered = cfgMode == TransportMode.SIP && callControl?.isReady != true
        if (ipChanged || notRegistered) {
            if (ipChanged) broadcastLog("Network changed: $currentLocalIp → $newIp")
            else broadcastLog("Network recovered, reconnecting...")
            reconnect()
        }
    }

    private fun hasConfig(): Boolean = when (cfgMode) {
        TransportMode.SIP -> cfgServer.isNotEmpty()
        TransportMode.GATEWAY -> cfgGatewayUrl.isNotEmpty() && cfgGatewayToken.isNotEmpty()
    }

    private fun reconnect() {
        if (stopped || !hasConfig()) return
        val gen = initCoordinator.beginReconnect() ?: run {
            Log.i(TAG, "Reconnect skipped — already initializing")
            return
        }
        onlineSince = 0L
        broadcastLog("Reconnecting...")
        broadcastStatus("STARTING", "Reconnecting...")
        updateNotification(NotifState.WARN, "Connecting")

        // Tear down existing client
        orchestrator?.stop()
        callControl?.stop()
        orchestrator = null
        callControl = null

        thread(name = "gateway-reconnect") {
            try {
                initCallControl(gen)
            } finally {
                initCoordinator.finish(gen)
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        registerNetworkCallback()
        RootShell.init()
        thread(name = "stale-mixer-cleanup") { GsmCallManager.restoreStaleMixerState(this) }
        Log.i(TAG, "GatewayService created")
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> startGateway(intent)
            ACTION_STOP -> stopGateway()
            ACTION_RELOAD_STATS -> reloadStats()
            ACTION_DIAL -> dialFromDialler(intent)
            else -> startGateway(intent)
        }
        return START_STICKY
    }

    private fun dialFromDialler(intent: Intent?) {
        val number = intent?.getStringExtra(EXTRA_NUMBER) ?: return
        orchestrator?.initiateDiallerCall(number)
            ?: broadcastLog("ERROR: Gateway not running — cannot bridge to SIP")
    }

    private fun reloadStats() {
        val totals = CallLogStore.getTotals(this)
        incomingCalls = totals.inCalls
        incomingDurationSec = totals.inDurationSec
        outgoingCalls = totals.outCalls
        outgoingDurationSec = totals.outDurationSec
        broadcastStatus(orchestrator?.bridgeState?.name ?: "IDLE", "Stats reloaded")
    }

    private fun startGateway(intent: Intent?) {
        // Guard: if the gateway is already running (call control exists and
        // we're not in stopped state), don't tear it down and restart.
        // This prevents redundant ACTION_START intents (e.g. from the
        // Activity opening, START_STICKY restart, or BootReceiver) from
        // killing an active SIP registration or call bridge.
        val gen = initCoordinator.beginStart()
        if (gen == null) {
            if (callControl == null) {
                // The client is still being built (STUN can take ~36 s); a second init would
                // create a second SipClient and orphan the first.
                Log.i(TAG, "startGateway: initialization in progress, skipping restart")
                broadcastStatus("STARTING", "Starting...")
                return
            }
            Log.i(TAG, "startGateway: already running, skipping restart")
            // Broadcast current state so the Activity picks up the live status
            val state = orchestrator?.bridgeState ?: CallOrchestrator.BridgeState.IDLE
            val registered = callControl?.isReady == true
            val info = when (state) {
                CallOrchestrator.BridgeState.IDLE ->
                    if (registered) callControl?.readyInfo ?: "Connected" else "Connected"
                else -> state.name
            }
            broadcastStatus(state.name, info)
            return
        }

        // Clean up any existing client before starting a new one
        orchestrator?.stop()
        callControl?.stop()
        orchestrator = null
        callControl = null

        // Load call stats from persistent store so counters survive restarts
        onlineSince = 0L
        val totals = CallLogStore.getTotals(this)
        incomingCalls = totals.inCalls
        incomingDurationSec = totals.inDurationSec
        outgoingCalls = totals.outCalls
        outgoingDurationSec = totals.outDurationSec
        currentCallStart = 0L

        val prefs = getSharedPreferences(GatewayPrefs.NAME, MODE_PRIVATE)
        val mode = TransportModeSelector.selectForStart(
            intentMode = intent?.getStringExtra(EXTRA_TRANSPORT),
            savedMode = prefs.getString(GatewayPrefs.KEY_TRANSPORT, null),
            intentServer = intent?.getStringExtra(EXTRA_SERVER),
            intentUser = intent?.getStringExtra(EXTRA_USER),
            hasSavedSipSettings = GatewayPrefs.hasSavedSipSettings(prefs),
        )
        val server = intent?.getStringExtra(EXTRA_SERVER) ?: prefs.getString("server", "sip.callagent.pro") ?: ""
        val persistedPort = prefs.getInt("port", 5060)
        val port = GatewayStartConfig.resolvePort(
            hasExplicitPort = intent?.hasExtra(EXTRA_PORT) == true,
            explicitPort = intent?.getIntExtra(EXTRA_PORT, persistedPort) ?: persistedPort,
            persistedPort = persistedPort,
        )
        val username = intent?.getStringExtra(EXTRA_USER) ?: prefs.getString("user", "") ?: ""
        val password = intent?.getStringExtra(EXTRA_PASS) ?: prefs.getString("pass", "") ?: ""
        val gatewayUrl = intent?.getStringExtra(EXTRA_GATEWAY_URL)
            ?: prefs.getString(GatewayPrefs.KEY_GATEWAY_URL, "") ?: ""
        val gatewayToken = intent?.getStringExtra(EXTRA_GATEWAY_TOKEN)
            ?: prefs.getString(GatewayPrefs.KEY_GATEWAY_TOKEN, "") ?: ""

        val lineId = intent?.getStringExtra(EXTRA_GATEWAY_LINE_ID)?.trim().takeUnless { it.isNullOrEmpty() }
            ?: prefs.getString(GatewayPrefs.KEY_GATEWAY_LINE_ID, null)?.trim().takeUnless { it.isNullOrEmpty() }
            ?: DEFAULT_LINE_ID
        val lineNumber = (intent?.getStringExtra(EXTRA_GATEWAY_LINE_NUMBER)
            ?: prefs.getString(GatewayPrefs.KEY_GATEWAY_LINE_NUMBER, null))?.trim()
            .takeUnless { it.isNullOrEmpty() }

        if (mode == TransportMode.SIP && (server.isEmpty() || username.isEmpty())) {
            Log.e(TAG, "Missing SIP configuration")
            broadcastLog("ERROR: Missing server or username")
            broadcastStatus("ERROR", "Missing SIP configuration")
            initCoordinator.finish(gen)
            stopSelf()
            return
        }
        if (mode == TransportMode.GATEWAY && (gatewayUrl.isEmpty() || gatewayToken.isEmpty())) {
            Log.e(TAG, "Missing gateway configuration")
            broadcastLog("ERROR: Missing gateway URL or token")
            broadcastStatus("ERROR", "Missing gateway configuration")
            initCoordinator.finish(gen)
            stopSelf()
            return
        }

        // Save for restart
        prefs.edit().apply {
            putString(GatewayPrefs.KEY_TRANSPORT, mode.prefValue)
            if (mode == TransportMode.SIP) {
                putString("server", server)
                putInt("port", port)
                putString("user", username)
                putString("pass", password)
            } else {
                putString(GatewayPrefs.KEY_GATEWAY_URL, gatewayUrl)
                putString(GatewayPrefs.KEY_GATEWAY_TOKEN, gatewayToken)
                putString(GatewayPrefs.KEY_GATEWAY_LINE_ID, lineId)
                putString(GatewayPrefs.KEY_GATEWAY_LINE_NUMBER, lineNumber ?: "")
            }
        }.apply()

        cfgMode = mode
        cfgServer = server
        cfgPort = port
        cfgUser = username
        cfgPass = password
        cfgGatewayUrl = gatewayUrl
        cfgGatewayToken = gatewayToken
        cfgLineId = lineId
        cfgLineNumber = lineNumber
        refreshMobileDataWarning()

        notifStatusText = "Connecting"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIFICATION_ID,
                buildNotification(NotifState.WARN, "Connecting"),
                ServiceInfo.FOREGROUND_SERVICE_TYPE_PHONE_CALL or
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            )
        } else {
            startForeground(
                NOTIFICATION_ID,
                buildNotification(NotifState.WARN, "Connecting")
            )
        }
        acquireLocks()

        // Run network I/O off the main thread (Android blocks sockets on main thread)
        thread(name = "gateway-init") {
            try {
                // Force-allow RECORD_AUDIO BEFORE SIP registration.
                // Magisk su takes 4+ seconds on first invocation (root server
                // startup).  Must complete before any calls can arrive.
                forceAllowRecordAudio()
                initCallControl(gen)
            } finally {
                initCoordinator.finish(gen)
            }
        }
    }

    /** Shared init — called from both startGateway and reconnect threads. */
    private fun initCallControl(gen: Int) {
        when (cfgMode) {
            TransportMode.SIP -> initSipClient(gen)
            TransportMode.GATEWAY -> initGatewayControl(gen)
        }
    }

    /** SayHi Gateway: no STUN, no SIP registration — the WebSocket client does its own connecting. */
    private fun initGatewayControl(gen: Int) {
        val localIp = getLocalIp()
        if (initCoordinator.isStale(gen)) return
        broadcastLog("Local IP: $localIp")

        val cc = try {
            createGatewayCallControl(this, cfgGatewayUrl, cfgGatewayToken, cfgLineId, cfgLineNumber)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to create gateway client: ${e.message}", e)
            broadcastLog("ERROR: Gateway client failed — ${e.message}")
            broadcastStatus("ERROR", "Gateway client failed: ${e.message}")
            return
        }
        attachCallControl(
            gen,
            localIp,
            cc,
            startedLog = "[v${BuildConfig.VERSION_NAME}] Gateway client started, connecting to " +
                (Uri.parse(cfgGatewayUrl).host ?: "?"),
            startedStatus = "Connecting to gateway",
        )
    }

    /** Shared SIP init (STUN + SipClient). */
    private fun initSipClient(gen: Int) {
        val localIp = getLocalIp()
        if (initCoordinator.isStale(gen)) return
        broadcastLog("Local IP: $localIp")

        // STUN: discover public IP for NAT traversal
        val stunResult = try { StunClient.discover() } catch (e: Exception) {
            Log.e(TAG, "STUN exception: ${e.javaClass.simpleName}: ${e.message}")
            null
        }
        val publicIp = stunResult?.publicIp ?: localIp
        if (initCoordinator.isStale(gen)) return
        if (stunResult != null) {
            broadcastLog("STUN public IP: ${stunResult.publicIp}:${stunResult.publicPort}")
        } else {
            broadcastLog("STUN failed, using local IP for SDP")
        }

        val sip = SipClient(
            username = cfgUser,
            password = cfgPass,
            serverDomain = cfgServer,
            serverPort = cfgPort,
            localIp = localIp,
            localPort = 5060,
            publicIp = publicIp
        )

        attachCallControl(
            gen,
            localIp,
            SipCallControl(sip),
            startedLog = "[v${BuildConfig.VERSION_NAME}] SIP client started, registering with $cfgServer:$cfgPort",
            startedStatus = "Registering with $cfgServer",
        )
    }

    /** Wire an orchestrator to [cc] and start it (the part of init shared by both transports). */
    private fun attachCallControl(
        gen: Int,
        localIp: String,
        cc: CallControlTransport,
        startedLog: String,
        startedStatus: String,
    ) {
        val orch = CallOrchestrator(this, cc)
        orch.listener = object : CallOrchestrator.OrchestratorListener {
            override fun onStateChanged(state: CallOrchestrator.BridgeState, info: String) {
                Log.i(TAG, "Bridge: $state - $info")
                val registered = cc.isReady

                // Track online time
                if (registered && onlineSince == 0L) {
                    onlineSince = System.currentTimeMillis()
                } else if (!registered && state == CallOrchestrator.BridgeState.IDLE) {
                    onlineSince = 0L
                }

                // Track call direction and number
                when (state) {
                    CallOrchestrator.BridgeState.GSM_RINGING -> {
                        currentCallIncoming = true
                        currentCallNumber = info.removePrefix("GSM call from ")
                    }
                    CallOrchestrator.BridgeState.GSM_DIALING -> {
                        currentCallIncoming = false
                        currentCallNumber = info.removePrefix("Dialing ")
                    }
                    else -> {}
                }

                // Track call start / end
                if (state == CallOrchestrator.BridgeState.BRIDGED && currentCallStart == 0L) {
                    currentCallStart = System.currentTimeMillis()
                    if (currentCallIncoming) incomingCalls++ else outgoingCalls++
                }
                if (state == CallOrchestrator.BridgeState.IDLE && currentCallStart != 0L) {
                    val dur = (System.currentTimeMillis() - currentCallStart) / 1000
                    if (currentCallIncoming) incomingDurationSec += dur
                    else outgoingDurationSec += dur
                    CallLogStore.addEntry(this@GatewayService, CallLogEntry(
                        direction = if (currentCallIncoming) "IN" else "OUT",
                        number = currentCallNumber,
                        timestamp = currentCallStart,
                        durationSec = dur
                    ))
                    currentCallStart = 0L
                    currentCallNumber = ""
                }

                // Map bridge state to notification status text
                val (notifState, statusText) = when (state) {
                    CallOrchestrator.BridgeState.IDLE ->
                        if (registered) NotifState.OK to "Connected"
                        else NotifState.WARN to "Connecting"
                    CallOrchestrator.BridgeState.GSM_DIALING ->
                        NotifState.OK to "Dialing"
                    CallOrchestrator.BridgeState.BRIDGED ->
                        NotifState.OK to "In-Call"
                    CallOrchestrator.BridgeState.GSM_RINGING,
                    CallOrchestrator.BridgeState.GSM_ANSWERED,
                    CallOrchestrator.BridgeState.SIP_CALLING,
                    CallOrchestrator.BridgeState.SIP_RINGING ->
                        NotifState.OK to "In-Call"
                    CallOrchestrator.BridgeState.TEARING_DOWN ->
                        NotifState.OK to "In-Call"
                }
                updateNotification(notifState, statusText)
                broadcastStatus(state.name, info)
            }

            override fun onError(error: String) {
                Log.e(TAG, "Orchestrator error: $error")
                broadcastLog("ERROR: $error")
                broadcastStatus("ERROR", error)
                if (cfgMode == TransportMode.GATEWAY) updateNotification(NotifState.ERROR, error)
            }

            override fun onRtpStats(stats: String) {
                broadcastLog("RTP: $stats")
            }
        }
        // Publish the orchestrator and the client together; a superseded or stopped init
        // installs nothing (the orchestrator was never started, the client never started).
        val published = initCoordinator.publish(gen) {
            currentLocalIp = localIp
            callControl = cc
            orchestrator = orch
        }
        if (!published) {
            Log.i(TAG, "Discarding superseded ${cc.name} client")
            cc.stop()
            return
        }
        orch.start()

        cc.logSink = { msg -> broadcastLog("${cc.name}: $msg") }
        GsmCallManager.logCallback = { msg -> broadcastLog("AUDIO: $msg") }
        cc.onConnectionLost = { reconnect() }

        try {
            cc.start()
            broadcastLog(startedLog)
            broadcastStatus("STARTING", startedStatus)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to start ${cc.name} client: ${e.message}", e)
            broadcastLog("ERROR: ${cc.name} start failed — ${e.message}")
            broadcastStatus("ERROR", "${cc.name} start failed: ${e.message}")
        }

        // A stop that landed between publish and start has already stopped (unstarted) objects;
        // what we just started would be orphaned, so undo it.
        if (initCoordinator.isStale(gen)) {
            Log.i(TAG, "Init superseded while starting — stopping the ${cc.name} client")
            orch.stop()
            cc.stop()
            if (orchestrator === orch) orchestrator = null
            if (callControl === cc) callControl = null
        }
    }

    private fun stopGateway() {
        if (!initCoordinator.stop()) return
        refreshMobileDataWarning()
        onlineSince = 0L
        Log.i(TAG, "Stopping gateway")
        orchestrator?.stop()
        callControl?.stop()
        orchestrator = null
        callControl = null
        releaseLocks()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
        broadcastStatus("STOPPED", "Gateway stopped")
    }

    override fun onDestroy() {
        unregisterNetworkCallback()
        stopGateway()
        super.onDestroy()
    }

    // ── Notification ────────────────────────────────────

    private fun createNotificationChannel() {
        val channel = NotificationChannel(
            CHANNEL_ID,
            getString(R.string.channel_name),
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = getString(R.string.channel_description)
            setShowBadge(false)
        }
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(channel)
    }

    private enum class NotifState { OK, WARN, ERROR }

    /** Current notification status text, kept in sync with bridge/SIP state. */
    private var notifStatusText = "Connecting"

    private fun buildNotification(state: NotifState = NotifState.ERROR, statusText: String = notifStatusText): Notification {
        val intent = Intent(this, MainActivity::class.java)
        val pi = PendingIntent.getActivity(
            this, 0, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val icon = when (state) {
            NotifState.OK -> R.drawable.ic_notif_check
            NotifState.WARN -> R.drawable.ic_notif_warning
            NotifState.ERROR -> R.drawable.ic_notif_cross
        }
        val builder = Notification.Builder(this, CHANNEL_ID)
            .setContentTitle(statusText)
            .setSmallIcon(icon)
            .setContentIntent(pi)
            .setOngoing(true)
            .setCategory(Notification.CATEGORY_SERVICE)
        if (mobileDataWarning.isNotEmpty()) builder.setContentText(mobileDataWarning)
        return builder.build()
            .apply { flags = flags or Notification.FLAG_NO_CLEAR }
    }

    private var lastNotifState = NotifState.WARN

    private fun updateNotification(state: NotifState = NotifState.ERROR, statusText: String? = null) {
        lastNotifState = state
        if (statusText != null) notifStatusText = statusText
        val nm = getSystemService(NotificationManager::class.java)
        nm.notify(NOTIFICATION_ID, buildNotification(state))
    }

    // ── Mobile-data warning ─────────────────────────────

    private fun isOnCellular(): Boolean {
        val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val network = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(network) ?: return false
        return caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) &&
            !caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
    }

    /**
     * GATEWAY mode carries audio over the data connection; on mobile data it can drop while a
     * GSM call is active.  Keep a warning in the notification and the UI while that applies.
     */
    private fun refreshMobileDataWarning() {
        val warning =
            if (!stopped && cfgMode == TransportMode.GATEWAY && isOnCellular()) MOBILE_DATA_WARNING else ""
        if (warning == mobileDataWarning) return
        mobileDataWarning = warning
        if (!stopped && callControl != null) updateNotification(lastNotifState)
        sendBroadcast(Intent(WARNING_ACTION).apply {
            setPackage(packageName)
            putExtra("warning", warning)
        })
    }

    // ── Wake / WiFi locks ───────────────────────────────

    private fun acquireLocks() {
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "gateway:sip").apply {
            acquire()
        }

        val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
        wifiLock = wm.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "gateway:wifi").apply {
            acquire()
        }
        Log.i(TAG, "Wake + WiFi locks acquired")
    }

    private fun releaseLocks() {
        wakeLock?.let { if (it.isHeld) it.release() }
        wifiLock?.let { if (it.isHeld) it.release() }
        wakeLock = null
        wifiLock = null
    }

    // ── Broadcast to MainActivity ────────────────────────

    private fun broadcastStatus(state: String, info: String) {
        val intent = Intent(STATUS_ACTION).apply {
            setPackage(packageName)
            putExtra("state", state)
            putExtra("info", info)
            putExtra("online_since", onlineSince)
            putExtra("in_calls", incomingCalls)
            putExtra("in_duration", incomingDurationSec)
            putExtra("out_calls", outgoingCalls)
            putExtra("out_duration", outgoingDurationSec)
            putExtra("warning", mobileDataWarning)
            // True only for the "transport is up" IDLE message (SIP: "SIP registered").
            putExtra("ready_info", callControl?.let { it.isReady && info == it.readyInfo } == true)
        }
        sendBroadcast(intent)
    }

    private fun broadcastLog(msg: String) {
        // Buffer for replay when activity resumes (receiver is only active in foreground)
        synchronized(logBuffer) {
            logBuffer.add(msg)
            if (logBuffer.size > LOG_BUFFER_SIZE) logBuffer.removeAt(0)
        }
        val intent = Intent(LOG_ACTION).apply {
            setPackage(packageName)
            putExtra("msg", msg)
        }
        sendBroadcast(intent)
    }

    // ── Network ─────────────────────────────────────────

    private fun getLocalIp(): String {
        try {
            val interfaces = NetworkInterface.getNetworkInterfaces()
            while (interfaces.hasMoreElements()) {
                val iface = interfaces.nextElement()
                if (iface.isLoopback || !iface.isUp) continue
                val addresses = iface.inetAddresses
                while (addresses.hasMoreElements()) {
                    val addr = addresses.nextElement()
                    if (addr is Inet4Address && !addr.isLoopbackAddress) {
                        return addr.hostAddress ?: continue
                    }
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to get local IP: ${e.message}")
        }
        return "0.0.0.0"
    }

    /**
     * Force-allow RECORD_AUDIO via appops using root (Magisk).
     *
     * Android's AppOpsService can revoke RECORD_AUDIO (app op 27) for
     * background apps even when runtime permission is granted.  On the
     * second call the screen is off and the system may deny AudioRecord.
     *
     * Called SYNCHRONOUSLY on the gateway-init thread BEFORE initSipClient().
     * This ensures the appops command completes before SIP registration,
     * so no incoming calls can arrive while it's still pending.
     *
     * On cold boot, the appops service is NOT available for ~45-60 seconds
     * after the kernel starts.  This method BLOCKS until the service appears,
     * intentionally delaying SIP registration.  No calls can arrive until
     * both appops is verified AND SIP is registered.
     *
     * CRITICAL: Must use --uid flag to set the UID-level mode.
     * `appops set <pkg>` sets the package mode, but AudioFlinger checks
     * the UID mode (set by PermissionController).  UID mode overrides
     * package mode, so without --uid the allow is ineffective on cold boot.
     */
    private fun forceAllowRecordAudio() {
        try {
            val pkg = packageName

            // Wait for appops service to become available (cold boot).
            // Blocking here is intentional — initSipClient() must not run
            // until appops is set, because SIP registration makes us
            // reachable for incoming calls and AudioRecord will be denied
            // without the permission.  Polls every 3s for up to 90s.
            val maxWaitMs = 90_000L
            val pollMs = 3_000L
            val waitStart = System.currentTimeMillis()
            while (System.currentTimeMillis() - waitStart < maxWaitMs) {
                val uidProbe = if (Build.VERSION.SDK_INT >= 29) "--uid " else ""
                val probe = RootShell.execForOutput(
                    "appops get ${uidProbe}$pkg RECORD_AUDIO 2>&1"
                )
                if (!probe.contains("Can't find service", ignoreCase = true)) {
                    val waited = System.currentTimeMillis() - waitStart
                    if (waited > 100) {
                        Log.i(TAG, "appops service ready after ${waited}ms")
                        broadcastLog("System services ready (${waited / 1000}s)")
                    }
                    break
                }
                val elapsed = (System.currentTimeMillis() - waitStart) / 1000
                Log.i(TAG, "appops service not ready (${elapsed}s), waiting...")
                broadcastLog("Waiting for system services... (${elapsed}s)")
                Thread.sleep(pollMs)
            }

            val t0 = System.currentTimeMillis()
            val autoRevoke = if (Build.VERSION.SDK_INT >= 30)
                "appops set $pkg AUTO_REVOKE_PERMISSIONS_IF_UNUSED ignore 2>&1; " else ""
            val uidFlag = if (Build.VERSION.SDK_INT >= 29) "--uid " else ""
            val result = RootShell.execForOutput(
                "killall com.google.android.permissioncontroller 2>/dev/null; " +
                "killall com.android.permissioncontroller 2>/dev/null; " +
                "pm grant $pkg android.permission.RECORD_AUDIO 2>&1; " +
                autoRevoke +
                "appops set ${uidFlag}$pkg RECORD_AUDIO allow 2>&1; " +
                "appops set $pkg RECORD_AUDIO allow 2>&1; " +
                "killall com.google.android.permissioncontroller 2>/dev/null; " +
                "killall com.android.permissioncontroller 2>/dev/null; " +
                "appops get ${uidFlag}$pkg RECORD_AUDIO 2>&1"
            )
            val elapsed = System.currentTimeMillis() - t0
            val allowed = result.contains("allow", ignoreCase = true)
            Log.i(TAG, "appops RECORD_AUDIO: [$result] ok=$allowed (${elapsed}ms)")
            broadcastLog("appops RECORD_AUDIO: ok=$allowed (${elapsed}ms)")

            if (!allowed) {
                val fb = RootShell.execForOutput(
                    "cmd appops set ${uidFlag}$pkg RECORD_AUDIO allow 2>&1; " +
                    "cmd appops set $pkg RECORD_AUDIO allow 2>&1; " +
                    "cmd appops get ${uidFlag}$pkg RECORD_AUDIO 2>&1"
                )
                Log.w(TAG, "appops fallback cmd: [$fb]")
                broadcastLog("appops fallback: [$fb]")
            } else {
                Log.d(TAG, "appops RECORD_AUDIO verified: allow")
            }
        } catch (e: Exception) {
            Log.w(TAG, "appops force-allow failed (non-root?): ${e.message}")
            broadcastLog("appops RECORD_AUDIO failed: ${e.message}")
        }
    }

    companion object {
        private const val TAG = "GatewayService"
        private const val LOG_BUFFER_SIZE = 200
        /** Ring buffer of recent log messages — survives activity pause/resume. */
        val logBuffer = mutableListOf<String>()

        /** Drain buffered logs.  Returns all messages and clears the buffer. */
        fun drainLogBuffer(): List<String> = synchronized(logBuffer) {
            val copy = logBuffer.toList()
            logBuffer.clear()
            copy
        }

        const val CHANNEL_ID = "gateway_channel"
        const val NOTIFICATION_ID = 1
        const val ACTION_START = "com.callagent.gateway.START"
        const val ACTION_STOP = "com.callagent.gateway.STOP"
        const val ACTION_RELOAD_STATS = "com.callagent.gateway.RELOAD_STATS"
        const val ACTION_DIAL = "com.callagent.gateway.DIAL"
        const val EXTRA_SERVER = "server"
        const val EXTRA_PORT = "port"
        const val EXTRA_USER = "user"
        const val EXTRA_PASS = "pass"
        const val EXTRA_TRANSPORT = "transport"
        const val EXTRA_GATEWAY_URL = "gateway_url"
        const val EXTRA_GATEWAY_TOKEN = "gateway_token"
        const val EXTRA_GATEWAY_LINE_ID = "gateway_line_id"
        const val EXTRA_GATEWAY_LINE_NUMBER = "gateway_line_number"
        const val EXTRA_NUMBER = "number"
        const val STATUS_ACTION = "com.callagent.gateway.STATUS"
        const val LOG_ACTION = "com.callagent.gateway.LOG"
        const val WARNING_ACTION = "com.callagent.gateway.WARNING"
        const val MOBILE_DATA_WARNING =
            "On mobile data: calls may drop during GSM calls. Use Wi-Fi."

        fun start(context: Context, settings: GatewaySettings) {
            val intent = Intent(context, GatewayService::class.java).apply {
                action = ACTION_START
                putExtra(EXTRA_TRANSPORT, settings.mode.prefValue)
                putExtra(EXTRA_SERVER, settings.server)
                putExtra(EXTRA_PORT, settings.port)
                putExtra(EXTRA_USER, settings.user)
                putExtra(EXTRA_PASS, settings.pass)
                putExtra(EXTRA_GATEWAY_URL, settings.gatewayUrl)
                putExtra(EXTRA_GATEWAY_TOKEN, settings.gatewayToken)
                putExtra(EXTRA_GATEWAY_LINE_ID, settings.lineId)
                putExtra(EXTRA_GATEWAY_LINE_NUMBER, settings.lineNumber ?: "")
            }
            context.startForegroundService(intent)
        }

        fun stop(context: Context) {
            val intent = Intent(context, GatewayService::class.java).apply {
                action = ACTION_STOP
            }
            context.startService(intent)
        }
    }
}
