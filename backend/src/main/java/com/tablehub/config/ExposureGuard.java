package com.tablehub.config;

import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * 暴露护栏：把"学生免密登录"和"对外开放"这两个状态做成互斥。
 *
 * <p>学号是半公开信息，免密登录等于"知道学号就是本人"，只在本机单用户场景下成立。
 * 一旦允许非本机访问（app.access.local-only=false），这套身份就不再是身份校验了，
 * 所以这里直接拒绝启动——不靠文档提醒，也不靠运维记得改。</p>
 *
 * <p>要用局域网/公网，先把 app.auth.student-login-mode 改成 password
 * （学生用管理者发的激活码设置密码），再放开 local-only。</p>
 */
@Component
public class ExposureGuard {

    private static final Logger log = LoggerFactory.getLogger(ExposureGuard.class);

    @Value("${app.access.local-only:true}")
    private boolean localOnly;

    @Value("${app.auth.student-login-mode:open}")
    private String studentLoginMode;

    @Value("${server.address:127.0.0.1}")
    private String bindAddress;

    @PostConstruct
    public void verify() {
        String mode = studentLoginMode == null ? "" : studentLoginMode.trim().toLowerCase();
        if (!mode.equals("open") && !mode.equals("password")) {
            throw new IllegalStateException("app.auth.student-login-mode 只能是 open 或 password，当前值：" + studentLoginMode);
        }
        if (!localOnly && "open".equals(mode)) {
            throw new IllegalStateException("""
                    拒绝启动：已经允许非本机访问（app.access.local-only=false），但学生仍是学号免密登录。
                    学号不是秘密，这等于任何人知道学号就能看该学生的答案。
                    请先把 app.auth.student-login-mode 设为 password（学生用激活码设置密码）再重启；
                    如果只是本机自用，请把 TABLEHUB_LOCAL_ONLY 改回 true。""");
        }
        if (!localOnly) {
            log.warn("已允许非本机访问（绑定 {}），学生登录方式=password。请确认前面有 HTTPS 反向代理，"
                    + "并把 CORS 来源改成本站实际地址。", bindAddress);
        }
    }
}
