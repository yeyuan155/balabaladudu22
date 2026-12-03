package com.tablehub.util;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;

public final class TextUtil {

    private TextUtil() {
    }

    /** 优先 UTF-8，往返不一致再按 GBK 解码（覆盖 Excel 导出的中文 CSV）。 */
    public static String decode(byte[] bytes) {
        if (bytes.length >= 3
                && (bytes[0] & 0xFF) == 0xEF
                && (bytes[1] & 0xFF) == 0xBB
                && (bytes[2] & 0xFF) == 0xBF) {
            return new String(bytes, 3, bytes.length - 3, StandardCharsets.UTF_8);
        }
        String utf8 = new String(bytes, StandardCharsets.UTF_8);
        if (Arrays.equals(utf8.getBytes(StandardCharsets.UTF_8), bytes)) {
            return utf8;
        }
        return new String(bytes, java.nio.charset.Charset.forName("GBK"));
    }

    public static String lower(String s) {
        return s == null ? "" : s.toLowerCase();
    }

    /** 去掉 LIKE 通配符，避免用户输入 % _ 变成模糊匹配。 */
    public static String stripWildcards(String s) {
        return s == null ? "" : s.replace("%", "").replace("_", "");
    }
}
