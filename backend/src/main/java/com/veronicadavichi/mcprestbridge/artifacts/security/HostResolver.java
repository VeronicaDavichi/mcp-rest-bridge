package com.veronicadavichi.mcprestbridge.artifacts.security;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.List;

/** DNS seam: production resolves via {@link InetAddress#getAllByName(String)}. */
@FunctionalInterface
public interface HostResolver {

    List<InetAddress> resolve(String host) throws UnknownHostException;
}
