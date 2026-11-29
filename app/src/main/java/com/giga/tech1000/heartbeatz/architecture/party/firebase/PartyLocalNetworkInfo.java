package com.giga.tech1000.heartbeatz.architecture.party.firebase;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.net.Inet4Address;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.util.Enumeration;

/**
 * Local IP / secret-port helpers for party host records (LAN hints only).
 * Pure utilities — no Firebase dependency.
 */
public final class PartyLocalNetworkInfo {

    private PartyLocalNetworkInfo() {}

    /**
     * Dynamic/private port derived from a stable user id (49152–65534).
     */
    public static int secretPortForUser(@Nullable String userId) {
        int hash = (userId != null) ? userId.hashCode() : 0;
        return 49152 + (Math.abs(hash) % 16383);
    }

    @NonNull
    public static String resolveLocalIpAddress() {
        String fallback = null;
        try {
            Enumeration<NetworkInterface> interfaces = NetworkInterface.getNetworkInterfaces();
            while (interfaces.hasMoreElements()) {
                NetworkInterface iface = interfaces.nextElement();
                if (iface.isLoopback() || !iface.isUp()) continue;
                String name = iface.getName();
                if (name == null) continue;
                if (name.contains("vm") || name.contains("veth") || name.contains("docker")
                        || name.contains("lo") || name.startsWith("br") || name.startsWith("vmnet")) {
                    continue;
                }
                Enumeration<InetAddress> addresses = iface.getInetAddresses();
                while (addresses.hasMoreElements()) {
                    InetAddress addr = addresses.nextElement();
                    if (addr.isLoopbackAddress()) continue;
                    if (addr instanceof Inet4Address) {
                        String host = addr.getHostAddress();
                        if (host == null) continue;
                        if (isPrivateIPv4(host)) return host;
                        if (fallback == null) fallback = host;
                    } else if (addr instanceof Inet6Address && fallback == null) {
                        String host = addr.getHostAddress();
                        if (host != null && !host.contains("%")) fallback = host;
                    }
                }
            }
        } catch (Exception ignored) {
        }
        return fallback != null ? fallback : "127.0.0.1";
    }

    public static boolean isPrivateIPv4(@Nullable String host) {
        if (host == null || host.isEmpty()) return false;
        return host.startsWith("10.")
                || host.startsWith("192.168.")
                || host.matches("172\\.(1[6-9]|2[0-9]|3[0-1])\\..*");
    }
}
