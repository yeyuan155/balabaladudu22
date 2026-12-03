package com.tablehub.service;

import org.springframework.stereotype.Service;

import javax.imageio.ImageIO;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Font;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 登录图形验证码：4 位字符，2 分钟有效，校验一次即作废。
 * 存在内存里即可——本系统是单实例部署，重启丢失验证码只会让正在登录的人重取一张。
 */
@Service
public class CaptchaService {

    private static final String ALPHABET = "23456789ABCDEFGHJKLMNPQRSTUVWXYZ";
    private static final int LENGTH = 4;
    private static final long TTL_MILLIS = 2 * 60 * 1000L;
    private static final int MAX_ENTRIES = 20000;

    private final SecureRandom random = new SecureRandom();
    private final Map<String, Entry> store = new ConcurrentHashMap<>();

    public Challenge create() {
        purgeIfNeeded();
        String id = UUID.randomUUID().toString().replace("-", "");
        StringBuilder code = new StringBuilder(LENGTH);
        for (int i = 0; i < LENGTH; i++) {
            code.append(ALPHABET.charAt(random.nextInt(ALPHABET.length())));
        }
        store.put(id, new Entry(code.toString(), System.currentTimeMillis() + TTL_MILLIS));
        return new Challenge(id, "data:image/png;base64," + render(code.toString()), TTL_MILLIS / 1000);
    }

    /** 校验并作废；过期的直接清掉 */
    public boolean verify(String id, String code) {
        if (id == null || id.isBlank() || code == null || code.isBlank()) {
            return false;
        }
        Entry entry = store.get(id);
        if (entry == null) {
            return false;
        }
        if (entry.expireAt < System.currentTimeMillis()) {
            store.remove(id);
            return false;
        }
        boolean ok = entry.code.equalsIgnoreCase(code.trim());
        if (ok) {
            store.remove(id);
        }
        return ok;
    }

    private void purgeIfNeeded() {
        long now = System.currentTimeMillis();
        if (store.size() < MAX_ENTRIES) {
            if (store.size() % 200 == 0) {
                store.entrySet().removeIf(e -> e.getValue().expireAt < now);
            }
            return;
        }
        store.entrySet().removeIf(e -> e.getValue().expireAt < now);
    }

    private String render(String code) {
        int width = 132;
        int height = 44;
        BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = image.createGraphics();
        try {
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.setColor(new Color(0xF4, 0xF6, 0xFA));
            g.fillRect(0, 0, width, height);
            // 干扰线
            for (int i = 0; i < 6; i++) {
                g.setColor(randomColor(150, 210));
                g.setStroke(new BasicStroke(1.2f));
                g.drawLine(random.nextInt(width), random.nextInt(height), random.nextInt(width), random.nextInt(height));
            }
            // 噪点
            for (int i = 0; i < 40; i++) {
                image.setRGB(random.nextInt(width), random.nextInt(height), randomColor(120, 200).getRGB());
            }
            // 字符：轻微旋转 + 上下抖动
            g.setFont(new Font(Font.SANS_SERIF, Font.BOLD, 26));
            for (int i = 0; i < code.length(); i++) {
                double angle = (random.nextDouble() - 0.5) * 0.5;
                int x = 12 + i * 28;
                int y = 32 + random.nextInt(5) - 2;
                g.rotate(angle, x, y);
                g.setColor(randomColor(30, 110));
                g.drawString(String.valueOf(code.charAt(i)), x, y);
                g.rotate(-angle, x, y);
            }
        } finally {
            g.dispose();
        }
        try (ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            ImageIO.write(image, "png", out);
            return Base64.getEncoder().encodeToString(out.toByteArray());
        } catch (Exception e) {
            throw new IllegalStateException("验证码生成失败：" + e.getMessage());
        }
    }

    private Color randomColor(int min, int max) {
        int bound = Math.max(1, max - min);
        return new Color(min + random.nextInt(bound), min + random.nextInt(bound), min + random.nextInt(bound));
    }

    public record Challenge(String id, String image, long expiresIn) {
    }

    private record Entry(String code, long expireAt) {
    }
}
