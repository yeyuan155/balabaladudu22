package com.tablehub.web;

import com.tablehub.common.ApiResponse;
import com.tablehub.common.BizException;
import com.tablehub.config.AuthFilter;
import com.tablehub.config.ClientIpResolver;
import com.tablehub.domain.AppUser;
import com.tablehub.service.AuthService;
import com.tablehub.service.CaptchaService;
import com.tablehub.service.LoginThrottle;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 登录接口：使用者用学号直接登录（学号须由管理者先登记进信息库），
 * 管理者用系统账号 + 密码登录。系统不提供自助注册。
 *
 * 防爆破：连续失败 3 次起要求图形验证码，失败次数再多直接按 IP / 账号限流（429）。
 */
@RestController
@RequestMapping("/api/auth")
public class AuthController {

    private static final Logger log = LoggerFactory.getLogger(AuthController.class);

    private final AuthService authService;
    private final CaptchaService captchaService;
    private final LoginThrottle loginThrottle;
    private final ClientIpResolver clientIpResolver;

    public AuthController(AuthService authService, CaptchaService captchaService, LoginThrottle loginThrottle,
                          ClientIpResolver clientIpResolver) {
        this.authService = authService;
        this.captchaService = captchaService;
        this.loginThrottle = loginThrottle;
        this.clientIpResolver = clientIpResolver;
    }

    /** 取一张图形验证码：返回 {id, image(dataURL), expiresIn} */
    @GetMapping("/captcha")
    public ApiResponse<CaptchaService.Challenge> captcha() {
        return ApiResponse.ok(captchaService.create());
    }

    /**
     * 给登录页用：告诉前端学生端要「只填学号」还是「学号 + 密码」。
     * 不涉及任何敏感信息，公开可访问。
     */
    @GetMapping("/mode")
    public ApiResponse<Map<String, Object>> mode() {
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("studentLoginMode", authService.studentPasswordMode() ? "password" : "open");
        return ApiResponse.ok(view);
    }

    /** 学生用激活码设置密码；成功后直接返回登录态，不用再登一次 */
    @PostMapping("/activate")
    public ApiResponse<AuthService.LoginResult> activate(@RequestBody Map<String, Object> body) {
        String studentNo = body.get("studentNo") == null ? "" : String.valueOf(body.get("studentNo"));
        String code = body.get("code") == null ? "" : String.valueOf(body.get("code"));
        String password = body.get("password") == null ? "" : String.valueOf(body.get("password"));
        return ApiResponse.ok(authService.activate(studentNo, code, password));
    }

    @PostMapping("/login")
    public ApiResponse<AuthService.LoginResult> login(@RequestBody Map<String, Object> body,
                                                      HttpServletRequest request) {
        Object rawNo = body.get("studentNo") != null ? body.get("studentNo") : body.get("username");
        String account = rawNo == null ? "" : String.valueOf(rawNo).trim();
        String password = body.get("password") == null ? null : String.valueOf(body.get("password"));
        String ip = clientIp(request);

        loginThrottle.preCheck(ip, account);
        loginThrottle.recordAttempt(ip);
        int distinct = loginThrottle.noteAccount(ip, account);
        if (distinct == 5) {
            // 同一来源短时间换着学号试，典型的枚举行为：留痕，方便事后查
            log.warn("同一来源 {} 在 10 分钟内尝试了 {} 个不同学号，疑似批量枚举", ip, distinct);
        }

        if (loginThrottle.captchaRequired(ip, account)) {
            String captchaId = body.get("captchaId") == null ? null : String.valueOf(body.get("captchaId"));
            String captchaCode = body.get("captchaCode") == null ? null : String.valueOf(body.get("captchaCode"));
            if (captchaId == null || captchaId.isBlank() || captchaCode == null || captchaCode.isBlank()) {
                throw new BizException(428, "登录失败次数较多，请输入图形验证码");
            }
            if (!captchaService.verify(captchaId, captchaCode)) {
                loginThrottle.recordFailure(ip, account);
                throw new BizException(400, "验证码不正确或已过期，请刷新后重试");
            }
        }

        try {
            AuthService.LoginResult result = authService.login(account, password);
            loginThrottle.recordSuccess(account);
            log.info("登录成功：{}（{}）来自 {}，方式={}", result.username(), result.role(), ip,
                    authService.studentPasswordMode() ? "学号+密码" : "学号");
            return ApiResponse.ok(result);
        } catch (BizException e) {
            if (e.getCode() == 401 || e.getCode() == 403) {
                loginThrottle.recordFailure(ip, account);
            }
            log.warn("登录失败：账号 {} 来自 {}，原因：{}", account, ip, e.getMessage());
            throw e;
        }
    }

    /** 本人修改密码：改完旧令牌全部失效，需要用新密码重新登录 */
    @PostMapping("/password")
    public ApiResponse<Void> changePassword(@RequestBody Map<String, Object> body, HttpServletRequest request) {
        AppUser user = (AppUser) request.getAttribute(AuthFilter.ATTR_USER);
        String oldPassword = body.get("oldPassword") == null ? "" : String.valueOf(body.get("oldPassword"));
        String newPassword = body.get("newPassword") == null ? "" : String.valueOf(body.get("newPassword"));
        authService.changePassword(user, oldPassword, newPassword);
        return ApiResponse.ok();
    }

    /** 当前登录人信息（含角色与学科）；信息库改了学科，这里会同步更新 */
    @GetMapping("/me")
    public ApiResponse<Map<String, Object>> me(HttpServletRequest request) {
        AppUser user = (AppUser) request.getAttribute(AuthFilter.ATTR_USER);
        if (user == null) {
            throw new BizException(401, "请先登录");
        }
        user = authService.syncFromRoster(user);
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("id", user.getId());
        view.put("username", user.getUsername());
        view.put("name", user.getName());
        view.put("role", user.getRole());
        view.put("isAdmin", user.isAdmin());
        view.put("subjects", AuthService.parseSubjects(user.getSubjects()));
        view.put("subjectIds", user.getSubjectIds());
        return ApiResponse.ok(view);
    }

    private String clientIp(HttpServletRequest request) {
        return clientIpResolver.resolve(request);
    }
}
