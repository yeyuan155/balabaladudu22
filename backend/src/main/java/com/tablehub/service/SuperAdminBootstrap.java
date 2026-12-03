package com.tablehub.service;

import com.tablehub.domain.AppUser;
import com.tablehub.repo.UserRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

import java.util.Optional;

/**
 * 超级管理员：拥有全部权限，但不出现在「使用者 / 账号」列表里，只用来管理管理者与使用者。
 * 账号口令不写进源码：由 start-tablehub.ps1 从 backend/data/.super-admin 读取，
 * 以 TABLEHUB_SUPER_ADMIN_USER / TABLEHUB_SUPER_ADMIN_PASSWORD 注入。
 * 首次启动建号；已有同名账号但角色不是 SUPER 时提升为 SUPER。
 */
@Component
public class SuperAdminBootstrap implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(SuperAdminBootstrap.class);

    private final UserRepository userRepository;
    private final AuthService authService;

    @Value("${app.super-admin.username:}")
    private String username;

    @Value("${app.super-admin.password:}")
    private String password;

    public SuperAdminBootstrap(UserRepository userRepository, AuthService authService) {
        this.userRepository = userRepository;
        this.authService = authService;
    }

    @Override
    public void run(ApplicationArguments args) {
        if (username == null || username.isBlank() || password == null || password.isBlank()) {
            log.info("未配置超级管理员（data/.super-admin 缺失或为空），跳过初始化");
            return;
        }
        String account = username.trim();
        try {
            Optional<AppUser> existing = userRepository.findByUsername(account);
            if (existing.isPresent()) {
                AppUser user = existing.get();
                boolean changed = false;
                if (!user.isSuper()) {
                    user.setRole(AppUser.ROLE_SUPER);
                    changed = true;
                    log.info("已把账号 {} 提升为超级管理员", account);
                }
                if (Boolean.FALSE.equals(user.getEnabled())) {
                    user.setEnabled(Boolean.TRUE);
                    changed = true;
                }
                // data/.super-admin 是口令的唯一来源：改了文件重启即可换口令
                if (!authService.passwordMatches(user, password)) {
                    user.setPasswordHash(authService.hashPassword(password));
                    changed = true;
                    log.info("已按 data/.super-admin 重置超级管理员口令");
                }
                if (changed) {
                    userRepository.save(user);
                }
                return;
            }
            AppUser user = new AppUser();
            user.setUsername(account);
            user.setName("超级管理员");
            user.setPasswordHash(authService.hashPassword(password));
            user.setRole(AppUser.ROLE_SUPER);
            user.setEnabled(Boolean.TRUE);
            userRepository.save(user);
            log.info("已初始化超级管理员账号 {}", account);
        } catch (Exception e) {
            log.error("初始化超级管理员失败：{}", e.getMessage(), e);
        }
    }
}
