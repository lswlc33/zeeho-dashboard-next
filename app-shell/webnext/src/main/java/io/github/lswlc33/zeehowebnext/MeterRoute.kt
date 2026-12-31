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

internal data class MeterWifi(
    val route: MeterRoute?, val phone: InetAddress?, val ssid: String?, val needsCheck: Boolean,
    val online: Boolean = false,
)

// 无法确认地址时仍展示系统已连接的 Wi-Fi，但不提供可用于通信的路由。
internal fun selectMeterWifi(networks: List<MeterWifi>): MeterWifi? {
    val targets = networks.filter { it.route != null }
    if (targets.isEmpty()) return networks.singleOrNull()
    // A second unverified local network must not hide the recognized instrument.
    val known = targets.filterNot { it.needsCheck }
    return known.ifEmpty { targets }.singleOrNull()
}

// Android may redact the SSID between two reads of the same bound Wi-Fi.
internal fun MeterWifi.keepIdentity(previous: MeterWifi?): MeterWifi {
    if (previous?.ssid == null || ssid != null || route == null || route != previous.route ||
        phone != previous.phone || online != previous.online) return this
    return previous
}

// 网关和 DHCP 只提供只读查询的候选地址，不是仪表身份证明。
internal fun meterWifiCandidate(
    phone: InetAddress, prefix: Int, dhcp: InetAddress?, gateway: InetAddress?,
): InetAddress? {
    if (phone !is Inet4Address || !phone.isSiteLocalAddress || prefix !in 16..30) return null
    val hostMask = (1 shl (32 - prefix)) - 1
    if (dhcp != null && gateway != null && dhcp != gateway) return null
    val target = dhcp ?: gateway ?: run {
        val subnet = ByteBuffer.wrap(phone.address).int and hostMask.inv()
        InetAddress.getByAddress(ByteBuffer.allocate(4).putInt(subnet or 1).array())
    }
    if (!target.isSiteLocalAddress || !localAddress(phone, prefix, target)) return null
    val host = ByteBuffer.wrap(target.address).int and hostMask
    return target.takeIf { host != 0 && host != hostMask }
}

internal fun findMeterHotspotRoute(context: Context, diagnostic: ((String) -> Unit)? = null): MeterRoute? =
    findMeterWifi(context, allowCandidate = false, diagnostic = diagnostic)?.route

internal fun findMeterWifi(context: Context, allowCandidate: Boolean, diagnostic: ((String) -> Unit)? = null): MeterWifi? {
    val manager = context.getSystemService(ConnectivityManager::class.java) ?: return null
    @Suppress("DEPRECATION")
    val currentWifi = try { context.applicationContext.getSystemService(WifiManager::class.java)?.connectionInfo }
        catch (_: SecurityException) { null }
    val defaultAddress = InetAddress.getByName("192.168.0.1")
    val networks = manager.allNetworks
    val matches = networks.mapNotNull { network ->
        val caps = manager.getNetworkCapabilities(network) ?: return@mapNotNull null
        val link = manager.getLinkProperties(network) ?: return@mapNotNull null
        if (!caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) || caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) ||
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
        val gateways = link.routes.filter { it.isDefaultRoute }.mapNotNull { it.gateway as? Inet4Address }
            .filterNot { it.isAnyLocalAddress }.distinct()
        val gateway = gateways.firstOrNull()
        val dhcp = if (Build.VERSION.SDK_INT >= 30) link.dhcpServerAddress else null
        val validated = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
        val known = MeterCarP2p.isCarName(ssid) ||
            (ssid == null && dhcp == defaultAddress && gateway == null && !validated)
        val local = link.linkAddresses.singleOrNull { it.address is Inet4Address }
        val candidates = when {
            known -> listOfNotNull(dhcp, gateway, defaultAddress)
            !allowCandidate || caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_WIFI_P2P) -> return@mapNotNull null
            !validated && local != null && gateways.size <= 1 &&
                !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_CAPTIVE_PORTAL) ->
                listOfNotNull(meterWifiCandidate(local.address, local.prefixLength, dhcp, gateway))
            else -> emptyList()
        }
        val address = candidates.firstOrNull { target ->
            link.linkAddresses.any { localAddress(it.address, it.prefixLength, target) } &&
                link.routes.any { it.gateway?.isAnyLocalAddress != false && it.destination.prefixLength >= 16 && it.matches(target) } &&
                (known || VehicleP2pConnection.usable(link, target))
        }
        diagnostic?.invoke(
            "mode=wifi;ssidKnown=${ssid != null};instrumentName=${MeterCarP2p.isCarName(ssid)}" +
                ";gateway=${InstrumentSocketDiagnostics.localIpv4(gateway)};dhcp=${InstrumentSocketDiagnostics.localIpv4(dhcp)}" +
                ";target=${InstrumentSocketDiagnostics.localIpv4(address)}"
        )
        if (address == null) return@mapNotNull if (allowCandidate)
            MeterWifi(null, local?.address, ssid, needsCheck = true, online = validated) else null
        val phone = link.linkAddresses.first { localAddress(it.address, it.prefixLength, address) }.address
        MeterWifi(MeterRoute(address, network), phone, ssid, needsCheck = !known)
    }
    diagnostic?.invoke("mode=wifi;routeMatches=${matches.count { it.route != null }}")
    val wifi = selectMeterWifi(matches) ?: return null
    val route = wifi.route ?: return wifi
    if (wifi.needsCheck && networks.any { other ->
        other != route.network && (manager.getNetworkCapabilities(other)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true ||
            manager.getLinkProperties(other)?.routes?.any { it.destination.prefixLength >= 16 && it.matches(route.address) } == true)
    }) return wifi.copy(route = null)
    return wifi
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
