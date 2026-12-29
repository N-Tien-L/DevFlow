package io.devflow.notification.internal;

import java.net.Inet4Address;
import java.net.Inet6Address;
import java.net.InetAddress;

/**
 * Public-address policy for outbound webhook targets (design D6).
 *
 * <p>Only globally routable unicast addresses pass. Every private, loopback, link-local, CGNAT,
 * cloud-metadata, documentation, benchmark, multicast, unspecified, unique-local and IPv4-mapped
 * address whose embedded IPv4 fails these rules is rejected. The check is applied to every address a
 * DNS answer contains, both at admission and inside the pinned resolver, so a mixed answer cannot be
 * used to reach an internal service.
 */
final class ChatWebhookAddressPolicy {
    private ChatWebhookAddressPolicy() {
    }

    static boolean isPublic(InetAddress address) {
        if (address == null) {
            return false;
        }
        if (address.isAnyLocalAddress() || address.isLoopbackAddress() || address.isLinkLocalAddress()
                || address.isSiteLocalAddress() || address.isMulticastAddress()) {
            return false;
        }
        byte[] bytes = address.getAddress();
        if (bytes.length == 4) {
            return publicIpv4(bytes);
        }
        if (bytes.length == 16) {
            if (isIpv4Mapped(bytes)) {
                return publicIpv4(new byte[] {bytes[12], bytes[13], bytes[14], bytes[15]});
            }
            return publicIpv6(bytes);
        }
        return false;
    }

    private static boolean isIpv4Mapped(byte[] bytes) {
        for (int i = 0; i < 10; i++) {
            if (bytes[i] != 0) {
                return false;
            }
        }
        return bytes[10] == (byte) 0xff && bytes[11] == (byte) 0xff;
    }

    private static boolean publicIpv4(byte[] bytes) {
        int first = Byte.toUnsignedInt(bytes[0]);
        int second = Byte.toUnsignedInt(bytes[1]);
        int third = Byte.toUnsignedInt(bytes[2]);
        if (first == 0) {
            return false; // 0.0.0.0/8 "this network"
        }
        if (first >= 224) {
            return false; // multicast 224/4, reserved 240/4 and broadcast
        }
        if (first == 10 || (first == 172 && second >= 16 && second <= 31)
                || (first == 192 && second == 168)) {
            return false; // RFC 1918
        }
        if (first == 127) {
            return false; // loopback 127/8
        }
        if (first == 169 && second == 254) {
            return false; // link-local, cloud metadata 169.254.169.254
        }
        if (first == 100 && second >= 64 && second <= 127) {
            return false; // CGNAT 100.64/10
        }
        if (first == 192 && second == 0 && third == 0) {
            return false; // 192.0.0.0/24, Alibaba/OCI metadata .170/.171
        }
        if (first == 198 && (second == 18 || second == 19)) {
            return false; // benchmarking 198.18/15
        }
        if (first == 198 && second == 51 && third == 100) {
            return false; // TEST-NET-2 198.51.100/24
        }
        if (first == 203 && second == 0 && third == 113) {
            return false; // TEST-NET-3 203.0.113/24
        }
        if (first == 192 && second == 0 && third == 2) {
            return false; // TEST-NET-1 192.0.2/24
        }
        return true;
    }

    private static boolean publicIpv6(byte[] bytes) {
        int first = Byte.toUnsignedInt(bytes[0]);
        int second = Byte.toUnsignedInt(bytes[1]);
        int third = Byte.toUnsignedInt(bytes[2]);
        int fourth = Byte.toUnsignedInt(bytes[3]);
        if ((first & 0xfe) == 0xfc) {
            return false; // unique-local fc00::/7
        }
        if ((first & 0xe0) != 0x20) {
            return false; // only global unicast 2000::/3 is routable on the public internet
        }
        if (first == 0x20 && second == 0x01 && (third < 0x02 || (third == 0x0d && fourth == 0xb8))) {
            return false; // Teredo 2001::/32 and documentation 2001:db8::/32
        }
        if (first == 0x20 && second == 0x02) {
            return false; // 6to4 2002::/16 embeds an arbitrary IPv4 address
        }
        return true;
    }

    /** True for a literal IPv4/IPv6 address written in a URL authority. */
    static boolean isLiteral(String host) {
        if (host == null || host.isBlank()) {
            return false;
        }
        String value = host.startsWith("[") && host.endsWith("]")
                ? host.substring(1, host.length() - 1) : host;
        if (value.indexOf(':') >= 0) {
            return true;
        }
        return value.matches("\\d{1,3}(\\.\\d{1,3}){3}") || value.matches("\\d{1,10}");
    }

    static InetAddress literal(String host) {
        String value = host.startsWith("[") && host.endsWith("]")
                ? host.substring(1, host.length() - 1) : host;
        try {
            InetAddress address = InetAddress.getByName(value);
            return address instanceof Inet4Address || address instanceof Inet6Address ? address : null;
        } catch (java.net.UnknownHostException ex) {
            return null;
        }
    }
}
