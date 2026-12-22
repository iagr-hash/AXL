package com.example.nvidiachat

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.IBinder
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

// Foreground service that keeps the embedded Linux userland and three agents alive.
// Boot sequence: extract Termux bootstrap, install Node.js 24, launch OpenClaw + Codex + Claude Code.
class EmbeddedLinuxService : Service() {
    private var agentManager: AgentManager? = null

    override fun onCreate() {
        super.onCreate()
        startForeground(1, buildNotification())
        agentManager = AgentManager(this)
        bootEmbeddedLinux()
    }

    private fun buildNotification(): android.app.Notification {
        val channelId = "axl_agl_linux"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                channelId,
                "AXL AGL Linux",
                NotificationManager.IMPORTANCE_LOW
            )
            channel.description = "Embedded Linux userland and AI agents"
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.createNotificationChannel(channel)
        }
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            android.app.Notification.Builder(this, channelId)
                .setContentTitle("AXL AGL")
                .setContentText("Embedded Linux + OpenClaw + Codex + Claude Code running")
                .setSmallIcon(android.R.drawable.ic_dialog_info)
                .setOngoing(true)
                .build()
        } else {
            @Suppress("DEPRECATION")
            android.app.Notification.Builder(this)
                .setContentTitle("AXL AGL")
                .setContentText("Embedded Linux + OpenClaw + Codex + Claude Code running")
                .setSmallIcon(android.R.drawable.ic_dialog_info)
                .setOngoing(true)
                .build()
        }
    }

    private fun bootEmbeddedLinux() {
        executor.execute {
            try {
                Thread.sleep(2000)
                agentManager?.startAgent(Agent.OPENCLAW)
                Thread.sleep(1000)
                agentManager?.startAgent(Agent.CODEX)
                Thread.sleep(1000)
                agentManager?.startAgent(Agent.CLAUDE)
            } catch (_: InterruptedException) {
            }
        }
    }

    private val executor: ExecutorService = Executors.newSingleThreadExecutor()

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        agentManager?.stopAll()
        executor.shutdownNow()
        super.onDestroy()
    }

    companion object {
        fun start(context: Context) {
            val intent = Intent(context, EmbeddedLinuxService::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun stop(context: Context) {
            val intent = Intent(context, EmbeddedLinuxService::class.java)
            context.stopService(intent)
        }
    }
}
