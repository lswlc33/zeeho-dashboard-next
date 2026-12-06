package io.github.lswlc33.zeehowebnext

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.wifi.WifiInfo
import android.net.wifi.WifiManager
import android.os.Build
import io.github.lswlc33.zeehowebnext.CouiWallpaperManualRoute.WifiRouteCompatibility.localAddress
import java.io.IOException
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.ByteOrder

internal data class MeterRoute(val address: InetAddress, val network: Network?, private val local: InetAddress? = null) {
    fun socket(): Socket {
        val socket = network?.socketFactory?.createSocket() ?: Socket()
        try {
            if (local != null) socket.bind(InetSocketAddress(local, 0))
            return socket
        } catch (e: Exception) {
            socket.close()
            throw e
        }
    }

    fun connect(port: Int): Socket {
        val socket = socket()
        try {
            socket.connect(InetSocketAddress(address, port), 3000)
            return socket
        } catch (e: Exception) {
            socket.close()
            throw e
        }
    }
}

internal fun findMeterHotspotRoute(context: Context, diagnostic: ((String) -> Unit)? = null): MeterRoute? {
    val manager = context.getSystemService(ConnectivityManager::class.java) ?: return null
    @Suppress("DEPRECATION")
    val currentWifi = context.applicationContext.getSystemService(WifiManager::class.java)?.connectionInfo
    val defaultAddress = InetAddress.getByName("192.168.0.1")
    val matches = manager.allNetworks.mapNotNull { network ->
        val caps = manager.getNetworkCapabilities(network) ?: return@mapNotNull null
        val link = manager.getLinkProperties(network) ?: return@mapNotNull null
        if (!caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
            !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)) return@mapNotNull null

        fun ssid(info: WifiInfo?): String? = info?.ssid?.trim('"')?.takeUnless {
            it.isBlank() || it.equals(WifiManager.UNKNOWN_SSID, ignoreCase = true)
        }
        val transportWifi = if (Build.VERSION.SDK_INT >= 29) caps.transportInfo as? WifiInfo else null
        @Suppress("DEPRECATION")
        val ssid = ssid(transportWifi) ?: ssid(currentWifi?.takeIf { wifi ->
            wifi.ipAddress != 0 && link.linkAddresses.any { address ->
                val bytes = address.address.address
                bytes.size == 4 && ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).int ==
                    wifi.ipAddress
            }
        })
        val gateway = link.routes.firstOrNull { it.isDefaultRoute && it.hasGateway() && it.gateway is Inet4Address }?.gateway
        val dhcp = if (Build.VERSION.SDK_INT >= 30) link.dhcpServerAddress else null
        // 仪表热点可以只下发本地子网，不下发默认网关。
        val candidates = when {
            MeterCarP2p.isCarName(ssid) -> listOfNotNull(dhcp, gateway, defaultAddress)
            ssid == null && dhcp == defaultAddress && gateway == null &&
                !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) -> listOf(defaultAddress)
            else -> emptyList()
        }
        val address = candidates.firstOrNull { target ->
            link.linkAddresses.any { localAddress(it.address, it.prefixLength, target) } &&
                link.routes.any { !it.hasGateway() && it.destination.prefixLength >= 16 && it.matches(target) }
        }
        diagnostic?.invoke(
            "mode=wifi;ssidKnown=${ssid != null};instrumentName=${MeterCarP2p.isCarName(ssid)}" +
                ";gateway=${InstrumentSocketDiagnostics.localIpv4(gateway)};dhcp=${InstrumentSocketDiagnostics.localIpv4(dhcp)}" +
                ";target=${InstrumentSocketDiagnostics.localIpv4(address)}"
        )
        address?.let { MeterRoute(it, network) }
    }
    diagnostic?.invoke("mode=wifi;routeMatches=${matches.size}")
    return matches.singleOrNull()
}

internal fun meterRoute(context: Context, owner: String, groupInterface: String, diagnostic: ((String) -> Unit)? = null): MeterRoute {
    if (owner.isEmpty() && groupInterface.isEmpty()) {
        return findMeterHotspotRoute(context, diagnostic) ?: throw IOException(context.getString(R.string.cmota_no_hotspot))
    }
    diagnostic?.invoke("mode=p2p;groupOwnerPresent=${owner.isNotEmpty()};interfacePresent=${groupInterface.isNotEmpty()}")
    if (owner.isEmpty() || groupInterface.isEmpty()) throw IOException(context.getString(R.string.cmota_no_group_route))
    val address = InetAddress.getByName(owner)
    val local = NetworkInterface.getByName(groupInterface)?.interfaceAddresses?.singleOrNull {
        localAddress(it.address, it.networkPrefixLength.toInt(), address)
    } ?: throw IOException(context.getString(R.string.cmota_no_group_route))
    val manager = context.getSystemService(ConnectivityManager::class.java)
    val network = manager?.allNetworks?.singleOrNull {
        val link = manager.getLinkProperties(it)
        link?.interfaceName == groupInterface && link.linkAddresses.any { entry -> entry.address == local.address } &&
            manager.getNetworkCapabilities(it)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == false
    }
    diagnostic?.invoke(
        "mode=p2p;boundNetwork=${network != null};target=${InstrumentSocketDiagnostics.localIpv4(address)}" +
            ";local=${InstrumentSocketDiagnostics.localIpv4(local.address)}"
    )
    return MeterRoute(address, network, local.address)
}
