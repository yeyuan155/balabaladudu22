package com.tablehub.service;

import com.tablehub.common.BizException;
import org.springframework.stereotype.Service;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 登录限流 + 验证码升级：
 * - 同一 IP 或同一账号 10 分钟内失败 3 次起，登录必须带图形验证码（428）；
 * - 失败 15 次（同 IP）/ 8 次（同账号）后直接 429，等窗口过期再试；
 * - 登录成功清空该账号的失败记录（IP 记录保留，防同一台机器换号爆破）；
 * - 另按 IP 统计"全部登录尝试"（含成功的学号登录）：学号是免密的，只有把成功也计数，
 *   批量枚举"哪些学号已登记"才会被拦住。
 *
 * 单实例内存实现：计数随重启清零，够用且没有额外依赖。
 */
@Service
public class LoginThrottle {

    private static final long WINDOW_MILLIS = 10 * 60 * 1000L;
    private static final int CAPTCHA_AFTER = 3;
    private static final int BLOCK_IP_AFTER = 15;
    private static final int BLOCK_ACCOUNT_AFTER = 8;
    private static final int BLOCK_ATTEMPT_IP_AFTER = 40;
    private static final int MAX_KEYS = 50000;

    private final Map<String, Deque<Long>> failures = new ConcurrentHashMap<>();
    private final Map<String, Deque<Long>> attempts = new ConcurrentHashMap<>();
    /** 每个来源最近试过哪些学号（用于识别"换着学号枚举"） */
    private final Map<String, Map<String, Long>> accountsByIp = new ConcurrentHashMap<>();

    /** 登录前先过这一关：返回非空表示该等这么多秒再试 */
    public void preCheck(String ip, String account) {
        String ipKey = key("ip", ip);
        String accountKey = key("acc", account);
        long now = System.currentTimeMillis();
        long attemptWait = waitSeconds(attempts, key("try", ip), BLOCK_ATTEMPT_IP_AFTER, now);
        if (attemptWait > 0) {
            throw new BizException(429, "本机登录尝试过于频繁，请 " + attemptWait + " 秒后再试");
        }
        long ipWait = waitSeconds(failures, ipKey, BLOCK_IP_AFTER, now);
        if (ipWait > 0) {
            throw new BizException(429, "登录尝试过于频繁，请 " + ipWait + " 秒后再试");
        }
        long accWait = waitSeconds(failures, accountKey, BLOCK_ACCOUNT_AFTER, now);
        if (accWait > 0) {
            throw new BizException(429, "该账号连续登录失败次数过多，请 " + accWait + " 秒后再试");
        }
    }

    /** 是否已经进入"必须带验证码"的阶段 */
    public boolean captchaRequired(String ip, String account) {
        long now = System.currentTimeMillis();
        return recentCount(failures, key("ip", ip), now) >= CAPTCHA_AFTER
                || recentCount(failures, key("acc", account), now) >= CAPTCHA_AFTER;
    }

    public void recordFailure(String ip, String account) {
        long now = System.currentTimeMillis();
        push(failures, key("ip", ip), now);
        push(failures, key("acc", account), now);
    }

    /** 记录一次登录尝试（成功也要记），用于拦住批量枚举学号 */
    public void recordAttempt(String ip) {
        push(attempts, key("try", ip), System.currentTimeMillis());
    }

    /**
     * 记下"这个来源试过这个学号"，返回该来源在窗口内试过的不同学号数量。
     * 免密模式下这是发现枚举的主要手段；password 模式下配合失败计数一起看。
     */
    public int noteAccount(String ip, String account) {
        long now = System.currentTimeMillis();
        long cutoff = now - WINDOW_MILLIS;
        Map<String, Long> seen = accountsByIp.computeIfAbsent(key("ipacc", ip), k -> new ConcurrentHashMap<>());
        seen.entrySet().removeIf(e -> e.getValue() < cutoff);
        if (account != null && !account.isBlank()) {
            seen.put(account.trim().toLowerCase(), now);
        }
        if (accountsByIp.size() > MAX_KEYS) {
            accountsByIp.entrySet().removeIf(e -> e.getValue().isEmpty());
        }
        return seen.size();
    }

    public void recordSuccess(String account) {
        failures.remove(key("acc", account));
    }

    private void push(Map<String, Deque<Long>> store, String key, long now) {
        if (store.size() > MAX_KEYS) {
            store.entrySet().removeIf(e -> {
                Deque<Long> queue = e.getValue();
                synchronized (queue) {
                    trim(queue, now);
                    return queue.isEmpty();
                }
            });
        }
        Deque<Long> queue = store.computeIfAbsent(key, k -> new ArrayDeque<>());
        synchronized (queue) {
            trim(queue, now);
            queue.addLast(now);
        }
    }

    private int recentCount(Map<String, Deque<Long>> store, String key, long now) {
        Deque<Long> queue = store.get(key);
        if (queue == null) {
            return 0;
        }
        synchronized (queue) {
            trim(queue, now);
            return queue.size();
        }
    }

    private long waitSeconds(Map<String, Deque<Long>> store, String key, int threshold, long now) {
        Deque<Long> queue = store.get(key);
        if (queue == null) {
            return 0;
        }
        synchronized (queue) {
            trim(queue, now);
            if (queue.size() < threshold) {
                return 0;
            }
            Long oldest = queue.peekFirst();
            if (oldest == null) {
                return 0;
            }
            long wait = (oldest + WINDOW_MILLIS - now) / 1000 + 1;
            return Math.max(1, wait);
        }
    }

    private void trim(Deque<Long> queue, long now) {
        while (!queue.isEmpty() && queue.peekFirst() < now - WINDOW_MILLIS) {
            queue.pollFirst();
        }
    }

    private String key(String type, String value) {
        return type + ":" + (value == null ? "" : value.trim().toLowerCase());
    }
}
