package com.veronicadavichi.mcprestbridge.artifacts.security;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.List;
import okhttp3.Dns;

/**
 * OkHttp DNS callback that never resolves again: the exact validated address
 * list from {@link SsrfGuard} is returned for the URL host.
 */
public final class PinnedDns implements Dns {

    private final List<InetAddress> addresses;

    public PinnedDns(List<InetAddress> addresses) {
        this.addresses = List.copyOf(addresses);
    }

    @Override
    public List<InetAddress> lookup(String hostname) throws UnknownHostException {
        if (addresses.isEmpty()) {
            throw new UnknownHostException("No pinned addresses");
        }
        return addresses;
    }
}
