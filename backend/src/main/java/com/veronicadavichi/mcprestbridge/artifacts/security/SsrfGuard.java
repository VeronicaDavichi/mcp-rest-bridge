package com.veronicadavichi.mcprestbridge.artifacts.security;

import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.UnknownHostException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * URL + DNS policy for {@code url->blob} downloads. It resolves the host once
 * and validates every returned address; callers must pin that result (see
 * {@link PinnedDns}) so the HTTP client never re-resolves.
 */
public final class SsrfGuard {

    public static final int MAX_URL_LENGTH = 2048;
    private static final int CONNECT_TIMEOUT_SECONDS = 3;
    private static final int CALL_TIMEOUT_SECONDS = 10;
    private static final Set<String> BLOCKED_HOSTS = Set.of(
            "localhost", "metadata", "metadata.google.internal");

    private final List<Integer> allowedPorts;
    private final HostResolver resolver;
    private final boolean enforcePrivateBlock;

    SsrfGuard(List<Integer> allowedPorts, HostResolver resolver, boolean enforcePrivateBlock) {
        this.allowedPorts = List.copyOf(allowedPorts);
        this.resolver = resolver;
        this.enforcePrivateBlock = enforcePrivateBlock;
    }

    public static SsrfGuard production(List<Integer> allowedPorts) {
        return new SsrfGuard(allowedPorts, host -> Arrays.asList(InetAddress.getAllByName(host)), true);
    }

    /** Test-only policy that keeps scheme/port/DNS pinning but permits loopback targets. */
    static SsrfGuard allowingLoopbackForTests(List<Integer> allowedPorts, HostResolver resolver) {
        return new SsrfGuard(allowedPorts, resolver, false);
    }

    public record Target(URI uri, String host, int port, List<InetAddress> addresses) {
    }

    public Target validate(String rawUrl) {
        if (rawUrl == null || rawUrl.isBlank()) {
            throw new SsrfException("URL 不能为空", "url_invalid");
        }
        if (rawUrl.length() > MAX_URL_LENGTH) {
            throw new SsrfException("URL 过长（上限 2048 字符）", "url_too_long");
        }
        URI uri;
        try {
            uri = new URI(rawUrl);
        } catch (URISyntaxException ex) {
            throw new SsrfException("URL 格式非法", "url_invalid");
        }
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
        if (!"http".equals(scheme) && !"https".equals(scheme)) {
            throw new SsrfException("仅支持 http/https URL", "scheme");
        }
        if (uri.getRawUserInfo() != null || (uri.getRawAuthority() != null && uri.getRawAuthority().contains("@"))) {
            throw new SsrfException("URL 不允许包含用户信息", "userinfo");
        }
        String rawHost = uri.getHost();
        if (rawHost == null || rawHost.isBlank()) {
            throw new SsrfException("URL 缺少合法主机名", "host");
        }
        String host = rawHost.startsWith("[") && rawHost.endsWith("]")
                ? rawHost.substring(1, rawHost.length() - 1) : rawHost;
        int defaultPort = "https".equals(scheme) ? 443 : 80;
        int port = uri.getPort() == -1 ? defaultPort : uri.getPort();
        if (port < 1 || port > 65535 || !allowedPorts.contains(port)) {
            throw new SsrfException("URL 端口不在允许范围内", "port");
        }
        if (enforcePrivateBlock && blockedHostname(host)) {
            throw new SsrfException("URL 主机名不允许访问", "hostname");
        }
        List<InetAddress> addresses;
        try {
            addresses = resolver.resolve(host);
        } catch (UnknownHostException ex) {
            throw new SsrfException("URL 主机无法解析", "dns");
        }
        if (addresses == null || addresses.isEmpty()) {
            throw new SsrfException("URL 主机无法解析", "dns");
        }
        if (enforcePrivateBlock) {
            for (InetAddress address : addresses) {
                if (isBlockedAddress(address)) {
                    throw new SsrfException("URL 目标地址不允许访问（内网/回环/保留地址）", "private_ip");
                }
            }
        }
        return new Target(uri, host, port, List.copyOf(addresses));
    }

    public static int connectTimeoutSeconds() {
        return CONNECT_TIMEOUT_SECONDS;
    }

    public static int callTimeoutSeconds() {
        return CALL_TIMEOUT_SECONDS;
    }

    static boolean blockedHostname(String host) {
        String normalized = host.toLowerCase(Locale.ROOT);
        while (normalized.endsWith(".")) {
            normalized = normalized.substring(0, normalized.length() - 1);
        }
        return BLOCKED_HOSTS.contains(normalized) || normalized.endsWith(".localhost");
    }

    static boolean isBlockedAddress(InetAddress address) {
        byte[] bytes = address.getAddress();
        if (bytes.length == 4) {
            return blockedV4(bytes, 0);
        }
        if (bytes.length != 16) {
            return true;
        }
        boolean ipv4Mapped = true;
        for (int i = 0; i < 10; i++) {
            if (bytes[i] != 0) {
                ipv4Mapped = false;
                break;
            }
        }
        if (ipv4Mapped && (bytes[10] & 0xff) == 0xff && (bytes[11] & 0xff) == 0xff) {
            return blockedV4(bytes, 12);
        }
        // IPv4-compatible (::a.b.c.d) and unspecified ::.
        boolean compatible = true;
        for (int i = 0; i < 12; i++) {
            if (bytes[i] != 0) {
                compatible = false;
                break;
            }
        }
        if (compatible) {
            return blockedV4(bytes, 12);
        }
        if (address.isAnyLocalAddress() || address.isLoopbackAddress()
                || address.isLinkLocalAddress() || address.isSiteLocalAddress()
                || address.isMulticastAddress()) {
            return true;
        }
        boolean uniqueLocal = (bytes[0] & 0xfe) == 0xfc;
        boolean linkLocal = (bytes[0] & 0xff) == 0xfe && (bytes[1] & 0xc0) == 0x80;
        return uniqueLocal || linkLocal;
    }

    private static boolean blockedV4(byte[] bytes, int offset) {
        int first = bytes[offset] & 0xff;
        int second = bytes[offset + 1] & 0xff;
        if (first == 0 || first == 10 || first == 127) {
            return true;
        }
        if (first == 169 && second == 254) {
            return true;
        }
        if (first == 172 && second >= 16 && second <= 31) {
            return true;
        }
        if (first == 192 && second == 168) {
            return true;
        }
        return first == 100 && second >= 64 && second <= 127;
    }

    static List<InetAddress> requireAllSafe(List<InetAddress> addresses) {
        List<InetAddress> safe = new ArrayList<>();
        for (InetAddress address : addresses) {
            if (isBlockedAddress(address)) {
                throw new SsrfException("URL 目标地址不允许访问（内网/回环/保留地址）", "private_ip");
            }
            safe.add(address);
        }
        return safe;
    }

    static boolean isV4(InetAddress address) {
        return address instanceof Inet4Address;
    }
}
