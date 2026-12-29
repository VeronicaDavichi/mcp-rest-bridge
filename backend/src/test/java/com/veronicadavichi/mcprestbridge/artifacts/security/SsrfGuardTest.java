package com.veronicadavichi.mcprestbridge.artifacts.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class SsrfGuardTest {

    private static HostResolver resolver(Map<String, List<String>> dns) {
        return host -> {
            List<String> ips = dns.get(host);
            if (ips == null) {
                throw new UnknownHostException(host);
            }
            List<InetAddress> addresses = new ArrayList<>();
            for (String ip : ips) {
                addresses.add(InetAddress.getByName(ip));
            }
            return addresses;
        };
    }

    private static SsrfGuard strict(Map<String, List<String>> dns) {
        return new SsrfGuard(List.of(80, 443), resolver(dns), true);
    }

    private static void assertBlocked(SsrfGuard guard, String url) {
        assertThatThrownBy(() -> guard.validate(url)).as(url).isInstanceOf(SsrfException.class);
    }

    @Test
    void rejectsTheEightAcceptanceCasesAndExtraShapes() {
        SsrfGuard guard = new SsrfGuard(List.of(80, 443), resolver(Map.of(
                "intranet.corp.local", List.of("10.1.2.3"),
                "rebind.example", List.of("93.184.216.34"),
                "example.com", List.of("93.184.216.34"),
                "127.0.0.1", List.of("127.0.0.1"),
                "169.254.169.254", List.of("169.254.169.254"),
                "::1", List.of("::1"),
                "::ffff:127.0.0.1", List.of("::ffff:127.0.0.1"),
                "0.0.0.0", List.of("0.0.0.0")
        )), true);
        assertBlocked(guard, "http://localhost:8080/");
        assertBlocked(guard, "http://localhost/");
        assertBlocked(guard, "http://127.0.0.1/");
        assertBlocked(guard, "http://169.254.169.254/latest/meta-data/");
        assertBlocked(guard, "http://intranet.corp.local/");
        assertBlocked(guard, "file:///etc/passwd");
        assertBlocked(guard, "http://[::1]/");
        assertBlocked(guard, "http://0.0.0.0/");
        assertBlocked(guard, "http://example.com:8080/");
        assertBlocked(guard, "http://user:pass@example.com/");
        assertBlocked(guard, "http://metadata.google.internal/");
        assertBlocked(guard, "http://[::ffff:127.0.0.1]/");
        assertBlocked(guard, "http://sub.localhost/");
        assertBlocked(guard, "http://localhost./");
        assertBlocked(guard, "http://example.com/" + "a".repeat(2100));
        assertBlocked(guard, "not a url");
        assertBlocked(guard, "");
        assertBlocked(guard, "ftp://example.com/file");

        assertThatThrownBy(() -> guard.validate("file:///etc/passwd"))
                .isInstanceOfSatisfying(SsrfException.class, ex -> assertThat(ex.reason()).isEqualTo("scheme"));
        assertThatThrownBy(() -> guard.validate("http://localhost/"))
                .isInstanceOfSatisfying(SsrfException.class, ex -> assertThat(ex.reason()).isEqualTo("hostname"));
        assertThatThrownBy(() -> guard.validate("http://127.0.0.1/"))
                .isInstanceOfSatisfying(SsrfException.class, ex -> assertThat(ex.reason()).isEqualTo("private_ip"));
        assertThatThrownBy(() -> guard.validate("http://user:pass@example.com/"))
                .isInstanceOfSatisfying(SsrfException.class, ex -> assertThat(ex.reason()).isEqualTo("userinfo"));
    }

    @Test
    void allowsPublicHttpAndHttpsButRejectsAnyBlockedAddressAmongResolvedIps() {
        SsrfGuard guard = strict(Map.of(
                "example.com", List.of("93.184.216.34"),
                "mixed.example", List.of("93.184.216.34", "10.0.0.7"),
                "cgnat.example", List.of("100.100.100.200"),
                "v6.example", List.of("2606:2800:220:1:248:1893:25c8:1946")
        ));
        SsrfGuard.Target http = guard.validate("http://example.com/ok");
        assertThat(http.port()).isEqualTo(80);
        assertThat(http.addresses()).hasSize(1);
        SsrfGuard.Target https = guard.validate("https://example.com/ok");
        assertThat(https.port()).isEqualTo(443);
        assertThat(guard.validate("https://v6.example/ok").addresses()).hasSize(1);

        assertThatThrownBy(() -> guard.validate("http://mixed.example/"))
                .isInstanceOfSatisfying(SsrfException.class, ex -> assertThat(ex.reason()).isEqualTo("private_ip"));
        assertThatThrownBy(() -> guard.validate("http://cgnat.example/"))
                .isInstanceOfSatisfying(SsrfException.class, ex -> assertThat(ex.reason()).isEqualTo("private_ip"));
    }

    @Test
    void blockedAddressMatrixCoversIpv4AndIpv6Ranges() throws Exception {
        for (String blocked : List.of("0.1.2.3", "10.0.0.1", "100.64.0.1", "100.100.100.200",
                "127.255.255.255", "169.254.1.1", "172.16.0.1", "172.31.255.255",
                "192.168.1.1", "::", "::1", "fc00::1", "fd12::1", "fe80::1", "ff02::1",
                "::ffff:127.0.0.1", "::ffff:10.0.0.1")) {
            assertThat(SsrfGuard.isBlockedAddress(InetAddress.getByName(blocked))).as(blocked).isTrue();
        }
        for (String allowed : List.of("8.8.8.8", "1.1.1.1", "93.184.216.34", "172.15.255.255",
                "100.63.255.255", "2001:4860:4860::8888")) {
            assertThat(SsrfGuard.isBlockedAddress(InetAddress.getByName(allowed))).as(allowed).isFalse();
        }
    }

    @Test
    void dnsIsResolvedOnceAndTheValidatedListIsPinned() throws Exception {
        AtomicInteger calls = new AtomicInteger();
        HostResolver rebinding = host -> {
            int call = calls.getAndIncrement();
            return List.of(InetAddress.getByName(call == 0 ? "93.184.216.34" : "127.0.0.1"));
        };
        SsrfGuard guard = new SsrfGuard(List.of(80, 443), rebinding, true);
        SsrfGuard.Target target = guard.validate("http://rebind.example/");
        assertThat(calls).hasValue(1);
        assertThat(target.addresses()).extracting(InetAddress::getHostAddress)
                .containsExactly("93.184.216.34");
        PinnedDns pinned = new PinnedDns(target.addresses());
        assertThat(pinned.lookup("rebind.example")).isEqualTo(target.addresses());
        assertThat(calls).hasValue(1);

        AtomicInteger secondCalls = new AtomicInteger();
        HostResolver privateFirst = host -> List.of(InetAddress.getByName(
                secondCalls.getAndIncrement() == 0 ? "127.0.0.1" : "93.184.216.34"));
        SsrfGuard second = new SsrfGuard(List.of(80, 443), privateFirst, true);
        assertThatThrownBy(() -> second.validate("http://rebind.example/"))
                .isInstanceOf(SsrfException.class);
        assertThat(secondCalls).hasValue(1);
    }

    @Test
    void rejectsNonHttpSchemeMalformedPortAndOversizedInput() {
        SsrfGuard guard = strict(Map.of("example.com", List.of("93.184.216.34")));
        assertThatThrownBy(() -> guard.validate("https://example.com:8080/"))
                .isInstanceOfSatisfying(SsrfException.class, ex -> assertThat(ex.reason()).isEqualTo("port"));
        assertThatThrownBy(() -> guard.validate("http://example.com/" + "x".repeat(2100)))
                .isInstanceOfSatisfying(SsrfException.class, ex -> assertThat(ex.reason()).isEqualTo("url_too_long"));
        assertThatThrownBy(() -> guard.validate("gopher://example.com/"))
                .isInstanceOfSatisfying(SsrfException.class, ex -> assertThat(ex.reason()).isEqualTo("scheme"));
        assertThat(Arrays.asList(guard.validate("http://example.com:80/x").port())).containsExactly(80);
    }
}
