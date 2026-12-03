package com.tablehub.service;

import com.tablehub.common.BizException;
import com.tablehub.domain.AppUser;
import com.tablehub.domain.RosterEntry;
import com.tablehub.repo.RosterRepository;
import com.tablehub.repo.UserRepository;
import jakarta.annotation.PostConstruct;
import jakarta.persistence.EntityManager;
import jakarta.persistence.Query;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import javax.crypto.Mac;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * 账号体系：学号登录（免密，学号需先登记进人员信息库）、管理者账号登录、令牌校验、学科范围。
 *
 * 学科由管理者在信息库统一录入，使用者登录时按信息库下发；
 * 令牌是无状态 HMAC 签名串，服务重启后依旧有效（过期时间 12 小时，可在 application.yml 调整）。
 */
@Service
public class AuthService {

    private static final Logger log = LoggerFactory.getLogger(AuthService.class);
    private static final Pattern PASSWORD = Pattern.compile("^(?=.*[A-Za-z])(?=.*\\d)[A-Za-z0-9!@#$%^&*._-]{8,32}$");
    /** 学号：4–32 位字母、数字，允许 - 或 _ */
    private static final Pattern STUDENT_NO = Pattern.compile("^[A-Za-z0-9_-]{4,32}$");
    private static final int ITERATIONS = 120_000;

    private static final String SHEET_IDS_BY_ASSET = "SELECT s.id FROM t_sheet s JOIN t_table_asset a ON s.asset_id = a.id"
            + " WHERE a.status = 'READY' AND a.id IN (:assetIds)";

    private final UserRepository userRepository;
    private final RosterRepository rosterRepository;
    private final EntityManager entityManager;
    private final SubjectService subjectService;
    private final SheetSubjectService sheetSubjectService;
    private final SecureRandom random = new SecureRandom();

    /** 令牌签名密钥：由启动脚本从 data/.auth-secret 注入；旧的公开默认值一律拒绝启动 */
    @Value("${app.auth.secret:}")
    private String secret;

    private static final String LEAKED_SECRET = "tablehub-local-secret-change-me";
    private static final int MIN_SECRET_LENGTH = 32;

    @Value("${app.auth.token-hours:12}")
    private long tokenHours;

    /**
     * 学生登录方式：
     * open     —— 学号即登录（只允许本机使用；对外暴露会被 ExposureGuard 拒绝启动）
     * password —— 学号 + 本人密码（首次用管理者发的激活码设置密码）
     */
    @Value("${app.auth.student-login-mode:open}")
    private String studentLoginMode;

    /** 激活码有效期（天） */
    @Value("${app.auth.activation-days:7}")
    private long activationDays;

    /** 管理者初始口令的存放位置（首次启动随机生成写入，登录后应改掉并清空该文件） */
    @Value("${app.admin.seed-file:./data/.admin-init}")
    private String seedFile;

    /** 首次启动要创建的管理者账号，格式 username:姓名，多个用逗号分隔；留空则不创建 */
    @Value("${app.admin.seed-accounts:admin:管理员}")
    private String seedAccounts;

    public AuthService(UserRepository userRepository, RosterRepository rosterRepository, EntityManager entityManager,
                       SubjectService subjectService, SheetSubjectService sheetSubjectService) {
        this.userRepository = userRepository;
        this.rosterRepository = rosterRepository;
        this.entityManager = entityManager;
        this.subjectService = subjectService;
        this.sheetSubjectService = sheetSubjectService;
    }

    /** 首次启动按配置创建管理者账号（已存在则跳过）；初始口令随机生成，写在 data/.admin-init */
    @PostConstruct
    public void seedAdmins() {
        requireStrongSecret();
        if (seedAccounts == null || seedAccounts.isBlank()) {
            log.info("未配置 app.admin.seed-accounts，跳过管理者初始化");
            return;
        }
        for (String item : seedAccounts.split(",")) {
            String[] parts = item.trim().split(":", 2);
            if (parts.length < 2 || parts[0].isBlank()) {
                log.warn("跳过格式不对的管理者配置：{}（应为 username:姓名）", item);
                continue;
            }
            seed(parts[0].trim(), parts[1].trim());
        }
    }

    /** 随机初始口令：12 位，去掉容易看错的 0/O/1/l，至少含一个字母和一个数字 */
    private String randomPassword() {
        String letters = "ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnpqrstuvwxyz";
        String digits = "23456789";
        String all = letters + digits;
        StringBuilder sb = new StringBuilder(12);
        sb.append(letters.charAt(random.nextInt(letters.length())));
        sb.append(digits.charAt(random.nextInt(digits.length())));
        for (int i = 2; i < 12; i++) {
            sb.append(all.charAt(random.nextInt(all.length())));
        }
        // 打乱前两位的位置，避免所有口令都以字母+数字开头
        char[] chars = sb.toString().toCharArray();
        for (int i = chars.length - 1; i > 0; i--) {
            int j = random.nextInt(i + 1);
            char tmp = chars[i];
            chars[i] = chars[j];
            chars[j] = tmp;
        }
        return new String(chars);
    }

    /** 密钥留空、过短或是仓库里公开过的默认值，拒绝启动，避免任何人都能离线签出管理者令牌 */
    private void requireStrongSecret() {
        if (secret == null || secret.isBlank()) {
            throw new IllegalStateException("未配置 app.auth.secret：请用 start-tablehub.ps1 启动（会自动生成 data/.auth-secret 并注入）");
        }
        String trimmed = secret.trim();
        if (trimmed.equals(LEAKED_SECRET) || trimmed.length() < MIN_SECRET_LENGTH) {
            throw new IllegalStateException("app.auth.secret 仍是默认值或长度不足 " + MIN_SECRET_LENGTH + " 位，请换一个随机密钥后重启");
        }
        secret = trimmed;
    }

    private void seed(String username, String name) {
        try {
            String saved = readSeedPassword(username);
            if (userRepository.existsByUsername(username)) {
                return;
            }
            String password = saved != null ? saved : randomPassword();
            AppUser user = new AppUser();
            user.setUsername(username);
            user.setName(name);
            user.setPasswordHash(hashPassword(password));
            user.setRole(AppUser.ROLE_ADMIN);
            user.setEnabled(Boolean.TRUE);
            userRepository.save(user);
            if (saved == null && !appendSeed(username, password)) {
                log.warn("管理者账号 {} 已创建，但初始口令写入 {} 失败，请记下后立即修改", username, seedFile);
            }
            log.info("已初始化管理者账号 {}，初始口令见 {}（登录后请立即修改）", username, seedFile);
        } catch (Exception e) {
            log.warn("初始化管理者账号 {} 失败：{}", username, e.getMessage());
        }
    }

    private String readSeedPassword(String username) {
        try {
            java.nio.file.Path file = java.nio.file.Paths.get(seedFile);
            if (!java.nio.file.Files.exists(file)) {
                return null;
            }
            for (String line : java.nio.file.Files.readAllLines(file, StandardCharsets.UTF_8)) {
                String text = line.trim();
                if (text.isEmpty() || text.startsWith("#")) {
                    continue;
                }
                int eq = text.indexOf('=');
                if (eq > 0 && text.substring(0, eq).trim().equals(username)) {
                    String value = text.substring(eq + 1).trim();
                    if (!value.isEmpty()) {
                        return value;
                    }
                }
            }
        } catch (Exception e) {
            log.warn("读取 {} 失败：{}", seedFile, e.getMessage());
        }
        return null;
    }

    private boolean appendSeed(String username, String password) {
        try {
            java.nio.file.Path file = java.nio.file.Paths.get(seedFile);
            if (file.getParent() != null) {
                java.nio.file.Files.createDirectories(file.getParent());
            }
            boolean fresh = !java.nio.file.Files.exists(file);
            StringBuilder text = new StringBuilder();
            if (fresh) {
                text.append("# 管理者初始口令：首次启动随机生成，登录后请到「信息库」改掉，并把本文件删除或妥善保管\n");
            }
            text.append(username).append('=').append(password).append(System.lineSeparator());
            java.nio.file.Files.writeString(file, text.toString(), StandardCharsets.UTF_8,
                    java.nio.file.StandardOpenOption.CREATE,
                    fresh ? java.nio.file.StandardOpenOption.TRUNCATE_EXISTING
                            : java.nio.file.StandardOpenOption.APPEND);
            return true;
        } catch (Exception e) {
            log.warn("写入 {} 失败：{}", seedFile, e.getMessage());
            return false;
        }
    }

    // ---------------------------------------------------------------- 登录

    /**
     * 登录：管理者用系统账号 + 密码；
     * 使用者按 app.auth.student-login-mode 决定用「学号」还是「学号 + 密码」。
     */
    public LoginResult login(String username, String password) {
        if (username == null || username.isBlank()) {
            throw new BizException(400, "请输入学号");
        }
        String account = username.trim();
        Optional<AppUser> existing = userRepository.findByUsername(account);
        if (existing.isPresent() && existing.get().isAdmin()) {
            AppUser admin = existing.get();
            if (password == null || password.isEmpty()) {
                throw new BizException(400, "管理者账号请填写密码");
            }
            if (!verifyPassword(password, admin.getPasswordHash())) {
                throw new BizException(401, "账号或密码不对");
            }
            if (Boolean.FALSE.equals(admin.getEnabled())) {
                throw new BizException(403, "该账号已被停用，请联系管理者");
            }
            admin.setLastLoginAt(LocalDateTime.now());
            userRepository.save(admin);
            return loginResult(admin);
        }
        return loginResult(loginByStudentNo(account, password, existing.orElse(null)));
    }

    public boolean studentPasswordMode() {
        return "password".equalsIgnoreCase(studentLoginMode == null ? "" : studentLoginMode.trim());
    }

    /**
     * 学号登录：学号必须先由管理者登记进信息库；姓名与学科都以信息库为准。
     * password 模式下还必须校验本人密码——这正是"学号不是凭据"的关键。
     */
    private AppUser loginByStudentNo(String studentNo, String password, AppUser existing) {
        if (!STUDENT_NO.matcher(studentNo).matches()) {
            throw new BizException(400, "学号格式不对，请检查后再试");
        }
        RosterEntry roster = rosterRepository.findFirstByStudentNo(studentNo)
                .orElseThrow(() -> new BizException(403, "该学号还没有在信息库登记，请联系管理者"));
        if (studentPasswordMode()) {
            if (!roster.isActivated()) {
                throw new BizException(403, "该学号还没有设置密码，请用管理者发的激活码先激活");
            }
            if (password == null || password.isBlank()) {
                throw new BizException(400, "请输入密码");
            }
            if (!verifyPassword(password, roster.getPasswordHash())) {
                throw new BizException(401, "学号或密码不对");
            }
        }
        AppUser user = existing;
        if (user == null) {
            user = new AppUser();
            user.setUsername(studentNo);
            // 使用者不再设密码，占位一个随机口令哈希，避免空字段
            user.setPasswordHash(hashPassword(java.util.UUID.randomUUID().toString()));
            user.setRole(AppUser.ROLE_USER);
            user.setEnabled(Boolean.TRUE);
        } else if (Boolean.FALSE.equals(user.getEnabled())) {
            throw new BizException(403, "该学号已被停用，请联系管理者");
        }
        user.setName(roster.getName());
        user.setSubjects(roster.getSubjects());
        user.setSubjectIds(roster.getSubjectIds() == null || roster.getSubjectIds().isBlank()
                ? joinIds(subjectService.resolveIds(parseSubjects(roster.getSubjects())))
                : roster.getSubjectIds());
        user.setLastLoginAt(LocalDateTime.now());
        userRepository.save(user);
        return user;
    }

    // ---------------------------------------------------------------- 学生激活 / 密码

    /** 8 位激活码：去掉 0/O/1/I/L 等易混字符，方便打印或口头分发 */
    public String randomActivationCode() {
        String alphabet = "ABCDEFGHJKMNPQRSTUVWXYZ23456789";
        StringBuilder sb = new StringBuilder(8);
        for (int i = 0; i < 8; i++) {
            sb.append(alphabet.charAt(random.nextInt(alphabet.length())));
        }
        return sb.toString();
    }

    /**
     * 管理者给某个学生发一个新的激活码：清掉旧密码、写新码（7 天有效），
     * 并让该学号已有的登录态立即失效。明文只在这次返回里出现一次。
     */
    public ActivationCode issueActivation(Long rosterId) {
        RosterEntry roster = rosterRepository.findById(rosterId)
                .orElseThrow(() -> new BizException(404, "信息库里没有这个人"));
        String code = randomActivationCode();
        roster.setPasswordHash(null);
        roster.setActivatedAt(null);
        roster.setActivationHash(hashPassword(code));
        roster.setActivationExpiresAt(LocalDateTime.now().plusDays(activationDays));
        roster.setUpdatedAt(LocalDateTime.now());
        rosterRepository.save(roster);
        userRepository.findByUsername(roster.getStudentNo()).ifPresent(u -> {
            u.bumpTokenVersion();
            userRepository.save(u);
        });
        log.info("管理者为学号 {}（{}）生成了新的激活码，{} 天内有效", roster.getStudentNo(), roster.getName(), activationDays);
        return new ActivationCode(roster.getId(), roster.getStudentNo(), roster.getName(), code,
                roster.getActivationExpiresAt());
    }

    /** 给所有"还没激活"的学生批量生成激活码（用于首次铺开或统一重置） */
    public List<ActivationCode> issueActivationsForPending(int limit) {
        List<RosterEntry> pending = rosterRepository.findByPasswordHashIsNull();
        if (pending.isEmpty()) {
            return List.of();
        }
        if (pending.size() > limit) {
            throw new BizException(400, "待激活的人有 " + pending.size() + " 个，一次最多生成 " + limit
                    + " 个，请先按条件筛选或用单人重置");
        }
        List<ActivationCode> codes = new ArrayList<>();
        LocalDateTime now = LocalDateTime.now();
        for (RosterEntry roster : pending) {
            String code = randomActivationCode();
            roster.setActivationHash(hashPassword(code));
            roster.setActivationExpiresAt(now.plusDays(activationDays));
            roster.setUpdatedAt(now);
            rosterRepository.save(roster);
            userRepository.findByUsername(roster.getStudentNo()).ifPresent(u -> {
                u.bumpTokenVersion();
                userRepository.save(u);
            });
            codes.add(new ActivationCode(roster.getId(), roster.getStudentNo(), roster.getName(), code,
                    roster.getActivationExpiresAt()));
        }
        log.info("管理者批量生成了 {} 个学生激活码", codes.size());
        return codes;
    }

    /** 学生用激活码设置密码；成功后直接返回登录态 */
    public LoginResult activate(String studentNo, String code, String password) {
        if (studentNo == null || studentNo.isBlank()) {
            throw new BizException(400, "请输入学号");
        }
        String account = studentNo.trim();
        RosterEntry roster = rosterRepository.findFirstByStudentNo(account)
                .orElseThrow(() -> new BizException(403, "该学号还没有在信息库登记，请联系管理者"));
        if (roster.isActivated()) {
            throw new BizException(400, "该学号已经设置过密码，请直接登录；忘记密码请联系管理者重置");
        }
        if (roster.getActivationHash() == null || roster.getActivationHash().isBlank()) {
            throw new BizException(403, "没有可用的激活码，请联系管理者重新生成");
        }
        if (roster.getActivationExpiresAt() != null && LocalDateTime.now().isAfter(roster.getActivationExpiresAt())) {
            throw new BizException(403, "激活码已过期，请联系管理者重新生成");
        }
        if (code == null || code.isBlank()) {
            throw new BizException(400, "请输入激活码");
        }
        String normalized = code.trim().toUpperCase(Locale.ROOT).replace(" ", "");
        if (!verifyPassword(normalized, roster.getActivationHash())) {
            throw new BizException(400, "激活码不对，请核对管理者发的那一串");
        }
        requireStrongPassword(password);
        roster.setPasswordHash(hashPassword(password));
        roster.setActivatedAt(LocalDateTime.now());
        roster.setActivationHash(null);
        roster.setActivationExpiresAt(null);
        roster.setUpdatedAt(LocalDateTime.now());
        rosterRepository.save(roster);

        AppUser user = userRepository.findByUsername(account).orElse(null);
        if (user != null) {
            // 之前免密登录发出去的令牌一律作废
            user.bumpTokenVersion();
            userRepository.save(user);
        }
        log.info("学号 {}（{}）已用激活码设置密码", roster.getStudentNo(), roster.getName());
        return loginResult(loginByStudentNo(account, password,
                userRepository.findByUsername(account).orElse(null)));
    }

    public record ActivationCode(Long id, String studentNo, String name, String code, LocalDateTime expiresAt) {
    }

    /** 信息库改了姓名或学科后，登录态里的账号信息随之同步 */
    public AppUser syncFromRoster(AppUser user) {
        if (user == null || user.getId() == null || user.isAdmin()) {
            return user;
        }
        Optional<RosterEntry> roster = rosterRepository.findFirstByStudentNo(user.getUsername());
        if (roster.isEmpty()) {
            return user;
        }
        String name = roster.get().getName();
        String subjects = roster.get().getSubjects();
        String subjectIds = roster.get().getSubjectIds();
        if (subjectIds == null || subjectIds.isBlank()) {
            subjectIds = joinIds(subjectService.resolveIds(parseSubjects(subjects)));
        }
        if (!java.util.Objects.equals(user.getName(), name) || !java.util.Objects.equals(user.getSubjects(), subjects)
                || !java.util.Objects.equals(user.getSubjectIds(), subjectIds)) {
            user.setName(name);
            user.setSubjects(subjects);
            user.setSubjectIds(subjectIds);
            userRepository.save(user);
        }
        return user;
    }

    private LoginResult loginResult(AppUser user) {
        return new LoginResult(issueToken(user), user.getId(), user.getUsername(), user.getName(), user.getRole(),
                parseSubjects(user.getSubjects()), LocalDateTime.now().plusHours(tokenHours));
    }

    public Optional<AppUser> resolveToken(String authorization) {
        if (authorization == null || authorization.isBlank()) {
            return Optional.empty();
        }
        String token = authorization.startsWith("Bearer ") ? authorization.substring(7).trim() : authorization.trim();
        int dot = token.indexOf('.');
        if (dot <= 0) {
            return Optional.empty();
        }
        String payload = token.substring(0, dot);
        String signature = token.substring(dot + 1);
        if (!constantEquals(signature, sign(payload))) {
            return Optional.empty();
        }
        try {
            String decoded = new String(Base64.getUrlDecoder().decode(payload), StandardCharsets.UTF_8);
            String[] parts = decoded.split("\\|");
            if (parts.length != 4 && parts.length != 5) {
                return Optional.empty();
            }
            long userId = Long.parseLong(parts[0]);
            long expireAt = Long.parseLong(parts[2]);
            if (expireAt < System.currentTimeMillis() / 1000) {
                return Optional.empty();
            }
            long version = parts.length == 5 ? Long.parseLong(parts[4]) : 0;
            Optional<AppUser> user = userRepository.findById(userId);
            if (user.isEmpty() || Boolean.FALSE.equals(user.get().getEnabled())) {
                return Optional.empty();
            }
            if (!user.get().getRole().equals(parts[1])) {
                return Optional.empty();
            }
            // 改密码/重置密码会 +1，旧令牌立刻作废
            if (user.get().getTokenVersion().longValue() != version) {
                return Optional.empty();
            }
            return user;
        } catch (Exception e) {
            return Optional.empty();
        }
    }

    private String issueToken(AppUser user) {
        long expireAt = System.currentTimeMillis() / 1000 + tokenHours * 3600;
        String payload = Base64.getUrlEncoder().withoutPadding().encodeToString(
                (user.getId() + "|" + user.getRole() + "|" + expireAt + "|" + user.getUsername()
                        + "|" + user.getTokenVersion())
                        .getBytes(StandardCharsets.UTF_8));
        return payload + "." + sign(payload);
    }

    private String sign(String payload) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            byte[] signed = mac.doFinal(payload.getBytes(StandardCharsets.UTF_8));
            return Base64.getUrlEncoder().withoutPadding().encodeToString(signed);
        } catch (Exception e) {
            throw new BizException(500, "令牌签名失败：" + e.getMessage());
        }
    }

    private boolean constantEquals(String a, String b) {
        if (a == null || b == null || a.length() != b.length()) {
            return false;
        }
        return MessageDigest.isEqual(a.getBytes(StandardCharsets.UTF_8), b.getBytes(StandardCharsets.UTF_8));
    }

    // ---------------------------------------------------------------- 口令

    /** 口令强度：8–32 位，至少一个字母 + 一个数字，允许常见符号 */
    public void requireStrongPassword(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new BizException(400, "请设置密码（8–32 位，字母+数字）");
        }
        if (!PASSWORD.matcher(raw).matches()) {
            throw new BizException(400, "密码需 8–32 位，且同时包含字母和数字（可使用 ! @ # $ % ^ & * . _ -）");
        }
    }

    /** 本人修改密码：校验旧密码 + 强度，改完让所有旧令牌失效 */
    public void changePassword(AppUser user, String oldPassword, String newPassword) {
        if (user == null || user.getId() == null) {
            throw new BizException(401, "请先登录");
        }
        AppUser current = userRepository.findById(user.getId())
                .orElseThrow(() -> new BizException(401, "账号不存在，请重新登录"));
        if (!current.isAdmin() && !current.isSuper()) {
            throw new BizException(403, "使用者用学号登记登录，没有密码可改");
        }
        if (oldPassword == null || oldPassword.isEmpty() || !passwordMatches(current, oldPassword)) {
            throw new BizException(400, "原密码不对");
        }
        requireStrongPassword(newPassword);
        if (passwordMatches(current, newPassword)) {
            throw new BizException(400, "新密码不能和原密码相同");
        }
        current.setPasswordHash(hashPassword(newPassword));
        current.bumpTokenVersion();
        userRepository.save(current);
        log.info("账号 {} 自行修改了密码，旧令牌已失效", current.getUsername());
    }

    public String hashPassword(String password) {
        byte[] salt = new byte[16];
        random.nextBytes(salt);
        String hash = pbkdf2(password, salt, ITERATIONS);
        return "pbkdf2$" + ITERATIONS + "$"
                + Base64.getEncoder().encodeToString(salt) + "$" + hash;
    }

    /** 口令是否与库里的哈希一致（超级管理员启动时用来判断要不要按配置文件重置口令） */
    public boolean passwordMatches(AppUser user, String raw) {
        return user != null && raw != null && !raw.isEmpty() && verifyPassword(raw, user.getPasswordHash());
    }

    private boolean verifyPassword(String password, String stored) {
        if (stored == null) {
            return false;
        }
        String[] parts = stored.split("\\$");
        if (parts.length != 4) {
            return false;
        }
        int iterations = Integer.parseInt(parts[1]);
        byte[] salt = Base64.getDecoder().decode(parts[2]);
        return constantEquals(pbkdf2(password, salt, iterations), parts[3]);
    }

    private String pbkdf2(String password, byte[] salt, int iterations) {
        try {
            PBEKeySpec spec = new PBEKeySpec(password.toCharArray(), salt, iterations, 256);
            byte[] key = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).getEncoded();
            spec.clearPassword();
            return Base64.getEncoder().encodeToString(key);
        } catch (Exception e) {
            throw new BizException(500, "口令加密失败：" + e.getMessage());
        }
    }

    // ---------------------------------------------------------------- 学科范围

    public static List<String> parseSubjects(String raw) {
        List<String> list = new ArrayList<>();
        if (raw == null || raw.isBlank()) {
            return list;
        }
        for (String part : raw.split("[,，、;；|]")) {
            String value = part.trim();
            if (!value.isEmpty() && !list.contains(value)) {
                list.add(value);
            }
        }
        return list;
    }

    /** 学科 ID 列表 → 逗号分隔串（写库用） */
    public static String joinIds(java.util.Collection<Long> ids) {
        if (ids == null || ids.isEmpty()) {
            return null;
        }
        StringBuilder sb = new StringBuilder();
        for (Long id : ids) {
            if (id == null) {
                continue;
            }
            if (sb.length() > 0) {
                sb.append(',');
            }
            sb.append(id);
        }
        return sb.length() == 0 ? null : sb.toString();
    }

    /** 使用者能查的学科名（仅展示用） */
    public List<String> subjectsOf(AppUser user) {
        return user == null || user.isAdmin() ? List.of() : parseSubjects(user.getSubjects());
    }

    /** 使用者能查的学科 ID；管理者返回 null 表示不限 */
    public Set<Long> subjectIdsOf(AppUser user) {
        if (user == null || user.isAdmin()) {
            return null;
        }
        Set<Long> ids = new LinkedHashSet<>();
        for (String part : parseSubjects(user.getSubjectIds())) {
            try {
                ids.add(Long.parseLong(part));
            } catch (NumberFormatException ignored) {
                // 脏数据忽略
            }
        }
        if (ids.isEmpty()) {
            // 老账号还没写 subject_ids：按名称回查一次科目库，兼容历史数据
            ids.addAll(subjectService.resolveIds(parseSubjects(user.getSubjects())));
        }
        return ids;
    }

    /** 使用者能查的工作表；返回 null 表示不限（管理者） */
    public Set<Long> allowedSheetIds(AppUser user) {
        Set<Long> subjectIds = subjectIdsOf(user);
        if (subjectIds == null) {
            return null;
        }
        if (subjectIds.isEmpty()) {
            return Set.of();
        }
        return sheetSubjectService.sheetIdsOfSubjects(subjectIds);
    }

    /** 使用者能看到的文件（至少含一张被授权的工作表）；返回 null 表示不限（管理者） */
    public Set<Long> allowedAssetIds(AppUser user) {
        Set<Long> sheets = allowedSheetIds(user);
        if (sheets == null) {
            return null;
        }
        if (sheets.isEmpty()) {
            return Set.of();
        }
        return sheetSubjectService.assetIdsOfSheets(sheets);
    }

    /** 单张工作表是否可见（管理者恒 true） */
    public boolean sheetAllowed(AppUser user, Long sheetId) {
        Set<Long> sheets = allowedSheetIds(user);
        if (sheets == null) {
            return true;
        }
        return sheetId != null && sheets.contains(sheetId);
    }

    /** 这些文件下的工作表 id */
    @SuppressWarnings("unchecked")
    public Set<Long> sheetIdsOfAssets(Set<Long> assetIds) {
        if (assetIds == null) {
            return null;
        }
        if (assetIds.isEmpty()) {
            return Set.of();
        }
        Query query = entityManager.createNativeQuery(SHEET_IDS_BY_ASSET);
        query.setParameter("assetIds", assetIds);
        Set<Long> ids = new LinkedHashSet<>();
        for (Object row : (List<Object>) query.getResultList()) {
            ids.add(((Number) row).longValue());
        }
        return ids;
    }

    /** 模板里的科目名称是否在允许范围内（先按科目库解析成 ID，再做交集） */
    public boolean subjectAllowed(AppUser user, String subject) {
        Set<Long> allowed = subjectIdsOf(user);
        if (allowed == null) {
            return true;
        }
        if (subject == null || subject.isBlank()) {
            return false;
        }
        Set<Long> wanted = subjectService.resolveIds(List.of(subject.trim()));
        for (Long id : wanted) {
            if (allowed.contains(id)) {
                return true;
            }
        }
        return false;
    }

    public record LoginResult(String token, Long id, String username, String name, String role,
                              List<String> subjects, LocalDateTime expireAt) {
    }
}
