package com.newgen.launcher

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.TrafficStats
import android.os.SystemClock
import android.widget.TextView
import androidx.core.view.isVisible
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Passive, device-wide traffic counters. Never runs the speed test or sends a probe. */
class NetworkStatus(private val view: TextView, private val scope: CoroutineScope) {
    private val manager = view.context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
    private var job: Job? = null

    fun show(enabled: Boolean) {
        view.isVisible = enabled
        if (!enabled) {
            job?.cancel()
            job = null
            view.text = ""
            return
        }
        if (job?.isActive == true) return
        job = scope.launch {
            var previous: Sample? = null
            while (isActive) {
                val current = withContext(Dispatchers.IO) {
                    val caps = runCatching { manager.getNetworkCapabilities(manager.activeNetwork) }.getOrNull()
                    val label = when {
                        caps == null -> "Offline"
                        !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) -> "Local only"
                        caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) -> "VPN"
                        caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "Ethernet"
                        caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "Wi-Fi"
                        else -> "Connected"
                    }
                    Sample(label, TrafficStats.getTotalRxBytes(), TrafficStats.getTotalTxBytes(), SystemClock.elapsedRealtime())
                }
                view.text = current.label(previous)
                previous = current
                delay(2000)
            }
        }
    }

    private data class Sample(val link: String, val rx: Long, val tx: Long, val time: Long) {
        fun label(old: Sample?): String {
            if (link == "Offline" || old == null || old.link != link || old.time >= time ||
                old.rx < 0 || old.tx < 0 || rx < old.rx || tx < old.tx) return link
            fun rate(bytes: Long) = "%.1f".format(bytes * 0.008 / (time - old.time))
            return "$link  ↓ ${rate(rx - old.rx)}  ↑ ${rate(tx - old.tx)} Mbps"
        }
    }
}
