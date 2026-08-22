package com.callagent.gateway.gsm

import android.app.Service
import android.content.Intent
import android.os.IBinder

class GatewayCallStreamingService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null
}
