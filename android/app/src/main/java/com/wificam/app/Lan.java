package com.wificam.app;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.LinkAddress;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;

import java.net.Inet4Address;
import java.net.InetAddress;
import java.util.ArrayList;
import java.util.List;

final class Lan {
    private final ConnectivityManager manager;

    Lan(Context context) {
        manager = context.getSystemService(ConnectivityManager.class);
    }

    List<LinkAddress> addresses() {
        List<LinkAddress> addresses = new ArrayList<>();
        for (Network network : manager.getAllNetworks()) {
            NetworkCapabilities caps = manager.getNetworkCapabilities(network);
            LinkProperties properties = manager.getLinkProperties(network);
            if (caps == null || properties == null || !(caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
                    || caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET))) continue;
            for (LinkAddress address : properties.getLinkAddresses()) {
                if (address.getAddress() instanceof Inet4Address && !address.getAddress().isLinkLocalAddress()) {
                    addresses.add(address);
                }
            }
        }
        return addresses;
    }

    boolean allows(InetAddress peer) {
        if (peer.isLoopbackAddress()) return true;
        if (!(peer instanceof Inet4Address) || peer.isAnyLocalAddress() || peer.isMulticastAddress()) return false;
        int peerBits = bits(peer);
        for (LinkAddress address : addresses()) {
            int prefix = address.getPrefixLength();
            if (prefix > 0 && ((peerBits ^ bits(address.getAddress())) >>> (32 - prefix)) == 0) return true;
        }
        return false;
    }

    private static int bits(InetAddress address) {
        int result = 0;
        for (byte octet : address.getAddress()) result = (result << 8) | (octet & 255);
        return result;
    }
}
