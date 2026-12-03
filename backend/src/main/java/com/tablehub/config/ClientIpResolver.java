package com.tablehub.config;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;

/**
 * 取客户端 IP：默认只信 TCP 连接的真实来源（getRemoteAddr）。
 * 只有当请求确实来自配置里声明的反向代理（app.trusted-proxies）时，才采信 X-Forwarded-For，
 * 否则任何人都能自己写一个 X-Forwarded-For 把登录限流、验证码、检索日志的 IP 全换掉。
 */
@Component
public class ClientIpResolver {

    private final List<long[]> cidrs = new ArrayList<>();
    private final List<String> exact = new ArrayList<>();

    public ClientIpResolver(@Value("${app.trusted-proxies:}") String raw) {
        if (raw == null || raw.isBlank()) {
            return;
        }
        for (String part : raw.split("[,;\\s]+")) {
            String value = part.trim();
            if (value.isEmpty()) {
                continue;
            }
            int slash = value.indexOf('/');
            if (slash > 0) {
                try {
                    cidrs.add(new long[]{
                            ipv4ToLong(value.substring(0, slash)),
                            Integer.parseInt(value.substring(slash + 1))
                    });
                } catch (Exception ignored) {
                    // 配置写错就当没配，宁可退回真实来源
                }
            } else {
                exact.add(normalize(value));
            }
        }
    }

    public String resolve(HttpServletRequest request) {
        String remote = request.getRemoteAddr();
        if (!isTrusted(remote)) {
            return remote;
        }
        String forwarded = request.getHeader("X-Forwarded-For");
        if (forwarded == null || forwarded.isBlank()) {
            return remote;
        }
        String[] parts = forwarded.split(",");
        for (int i = parts.length - 1; i >= 0; i--) {
            String ip = parts[i].trim();
            if (!ip.isEmpty() && !isTrusted(ip)) {
                return ip;
            }
        }
        return remote;
    }

    private boolean isTrusted(String ip) {
        if (ip == null || ip.isBlank()) {
            return false;
        }
        String value = normalize(ip);
        for (String item : exact) {
            if (item.equalsIgnoreCase(value)) {
                return true;
            }
        }
        if (cidrs.isEmpty()) {
            return false;
        }
        long numeric;
        try {
            numeric = ipv4ToLong(value);
        } catch (Exception e) {
            return false;
        }
        for (long[] range : cidrs) {
            int bits = (int) range[1];
            if (bits < 0 || bits > 32) {
                continue;
            }
            long mask = bits == 0 ? 0L : (0xFFFFFFFFL << (32 - bits)) & 0xFFFFFFFFL;
            if ((numeric & mask) == (range[0] & mask)) {
                return true;
            }
        }
        return false;
    }

    private String normalize(String ip) {
        String value = ip.trim();
        if (value.startsWith("::ffff:")) {
            value = value.substring(7);
        }
        return value;
    }

    private long ipv4ToLong(String ip) {
        String[] parts = ip.split("\\.");
        if (parts.length != 4) {
            throw new IllegalArgumentException("not ipv4: " + ip);
        }
        long result = 0;
        for (String part : parts) {
            int value = Integer.parseInt(part);
            if (value < 0 || value > 255) {
                throw new IllegalArgumentException("bad octet: " + part);
            }
            result = (result << 8) | value;
        }
        return result;
    }
}
