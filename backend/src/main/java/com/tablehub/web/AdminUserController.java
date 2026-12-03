package com.tablehub.web;

import com.tablehub.common.ApiResponse;
import com.tablehub.common.BizException;
import com.tablehub.config.AuthFilter;
import com.tablehub.domain.AppUser;
import com.tablehub.domain.RosterEntry;
import com.tablehub.repo.UserRepository;
import com.tablehub.service.AuthService;
import com.tablehub.service.RosterService;
import com.tablehub.service.SubjectService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 管理者专用：使用者账号的增删改查 */
@RestController
@RequestMapping("/api/admin/users")
public class AdminUserController {

    private final UserRepository userRepository;
    private final AuthService authService;
    private final RosterService rosterService;
    private final SubjectService subjectService;

    public AdminUserController(UserRepository userRepository, AuthService authService, RosterService rosterService,
                               SubjectService subjectService) {
        this.userRepository = userRepository;
        this.authService = authService;
        this.rosterService = rosterService;
        this.subjectService = subjectService;
    }

    @GetMapping
    public ApiResponse<List<Map<String, Object>>> list(@RequestParam(required = false) String keyword,
                                                       @RequestParam(required = false) String role) {
        List<Map<String, Object>> views = new ArrayList<>();
        for (AppUser user : userRepository.findAllByOrderByIdAsc()) {
            // 超级管理员是隐藏账号：任何列表、任何角色筛选都不出现
            if (user.isSuper()) {
                continue;
            }
            if (role != null && !role.isBlank() && !role.equalsIgnoreCase(user.getRole())) {
                continue;
            }
            if (keyword != null && !keyword.isBlank()) {
                String kw = keyword.trim().toLowerCase();
                boolean hit = (user.getUsername() != null && user.getUsername().toLowerCase().contains(kw))
                        || (user.getName() != null && user.getName().toLowerCase().contains(kw));
                if (!hit) {
                    continue;
                }
            }
            views.add(view(user));
        }
        return ApiResponse.ok(views);
    }

    @PostMapping
    public ApiResponse<Map<String, Object>> create(@RequestBody Map<String, Object> body,
                                                   HttpServletRequest request) {
        String name = str(body.get("name"));
        String studentNo = studentNo(body);
        String password = str(body.get("password"));
        List<String> subjects = list(body.get("subjects"));
        String role = str(body.get("role")).toUpperCase();

        if (studentNo.isEmpty() || name.isEmpty()) {
            throw new BizException(400, "姓名和账号都要填");
        }
        if (userRepository.existsByUsername(studentNo)) {
            throw new BizException(400, "账号 " + studentNo + " 已经有了");
        }
        if (AppUser.ROLE_SUPER.equals(role)) {
            throw new BizException(403, "超级管理员账号不允许通过接口创建");
        }
        AppUser current = (AppUser) request.getAttribute(AuthFilter.ATTR_USER);
        boolean makeAdmin = AppUser.ROLE_ADMIN.equals(role);
        if (makeAdmin && (current == null || !current.isSuper())) {
            throw new BizException(403, "只有超级管理员可以新增管理者账号");
        }
        if (password.isEmpty()) {
            throw new BizException(400, "请给这个账号设置密码（8 位以上，字母+数字）");
        }
        authService.requireStrongPassword(password);

        AppUser user = new AppUser();
        user.setUsername(studentNo);
        user.setName(name);
        user.setPasswordHash(authService.hashPassword(password));
        user.setEnabled(Boolean.TRUE);

        if (makeAdmin) {
            // 管理者不看学科，也不需要信息库登记
            user.setRole(AppUser.ROLE_ADMIN);
        } else {
            RosterEntry entry = rosterService.findPair(name, studentNo);
            if (entry == null) {
                throw new BizException(400, "信息库里没有「" + name + " / " + studentNo + "」，请先到「信息库」里加这条记录");
            }
            if (subjects.isEmpty()) {
                throw new BizException(400, "请至少给这个账号指定一个科目（科目来自「科目库」）");
            }
            subjectService.requireExist(subjects);
            user.setRole(AppUser.ROLE_USER);
            user.setSubjects(String.join(",", subjects));
        }
        userRepository.save(user);
        return ApiResponse.ok(view(user));
    }

    @PutMapping("/{id}")
    public ApiResponse<Map<String, Object>> update(@PathVariable Long id, @RequestBody Map<String, Object> body,
                                                    HttpServletRequest request) {
        AppUser current = (AppUser) request.getAttribute(AuthFilter.ATTR_USER);
        AppUser user = userRepository.findById(id)
                .orElseThrow(() -> new BizException(404, "账号不存在：" + id));
        if (user.isSuper()) {
            throw new BizException(403, "超级管理员账号不在这里维护");
        }
        boolean superCaller = current != null && current.isSuper();
        if (user.isAdmin() && !superCaller) {
            throw new BizException(403, "管理者账号只能由超级管理员修改");
        }
        boolean self = current != null && current.getId() != null && current.getId().equals(user.getId());
        if (body.containsKey("name") && !str(body.get("name")).isEmpty()) {
            user.setName(str(body.get("name")));
        }
        if (body.containsKey("subjects")) {
            List<String> subjects = list(body.get("subjects"));
            if (!subjects.isEmpty() && !user.isAdmin()) {
                user.setSubjects(String.join(",", subjects));
            }
        }
        if (body.containsKey("enabled")) {
            boolean enabled = Boolean.parseBoolean(String.valueOf(body.get("enabled")));
            if (self && !enabled) {
                throw new BizException(400, "不能停用当前登录的账号");
            }
            user.setEnabled(enabled);
        }
        if (body.containsKey("password") && !str(body.get("password")).isEmpty()) {
            String password = str(body.get("password"));
            authService.requireStrongPassword(password);
            user.setPasswordHash(authService.hashPassword(password));
            // 重置密码后旧令牌立刻失效
            user.bumpTokenVersion();
        }
        if (body.containsKey("role")) {
            String role = str(body.get("role")).toUpperCase();
            if (!superCaller) {
                throw new BizException(403, "只有超级管理员可以调整角色");
            }
            if (AppUser.ROLE_SUPER.equals(role)) {
                throw new BizException(403, "超级管理员账号不允许通过接口创建");
            }
            if (!AppUser.ROLE_ADMIN.equals(role) && !AppUser.ROLE_USER.equals(role)) {
                throw new BizException(400, "角色只能是 ADMIN 或 USER");
            }
            if (self && AppUser.ROLE_USER.equals(role)) {
                throw new BizException(400, "不能把当前登录的账号降为使用者");
            }
            user.setRole(role);
        }
        userRepository.save(user);
        return ApiResponse.ok(view(user));
    }

    /**
     * 批量操作：body {action:"disable"|"enable"|"delete", ids:[1,2,3]}。
     * 超级管理员永远跳过；管理者只有超级管理员能操作；当前登录账号也不能删。
     */
    @PostMapping("/batch")
    public ApiResponse<Map<String, Object>> batch(@RequestBody Map<String, Object> body,
                                                   HttpServletRequest request) {
        String action = str(body.get("action")).toLowerCase();
        if (!action.equals("disable") && !action.equals("enable") && !action.equals("delete")) {
            throw new BizException(400, "action 只能是 disable / enable / delete");
        }
        List<Long> ids = longList(body.get("ids"));
        if (ids.isEmpty()) {
            throw new BizException(400, "请先勾选要操作的账号");
        }
        AppUser current = (AppUser) request.getAttribute(AuthFilter.ATTR_USER);
        boolean superCaller = current != null && current.isSuper();
        int done = 0;
        int skipped = 0;
        for (Long id : ids) {
            AppUser user = userRepository.findById(id).orElse(null);
            if (user == null) {
                skipped++;
                continue;
            }
            if (user.isSuper()) {
                skipped++;
                continue;
            }
            if (user.isAdmin() && (current == null || !current.isSuper())) {
                skipped++;
                continue;
            }
            if (action.equals("delete")) {
                if (current != null && current.getId() != null && current.getId().equals(user.getId())) {
                    skipped++;
                    continue;
                }
                userRepository.delete(user);
                done++;
            } else {
                user.setEnabled(action.equals("enable"));
                userRepository.save(user);
                done++;
            }
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("action", action);
        result.put("done", done);
        result.put("skipped", skipped);
        result.put("message", "批量" + ("delete".equals(action) ? "删除" : ("enable".equals(action) ? "启用" : "停用"))
                + "完成：成功 " + done + " 个，跳过 " + skipped + " 个（"
                + (superCaller ? "超级管理员不可操作" : "管理者需由超级管理员操作") + "）");
        return ApiResponse.ok(result);
    }

    @DeleteMapping("/{id}")
    public ApiResponse<String> delete(@PathVariable Long id, HttpServletRequest request) {
        AppUser current = (AppUser) request.getAttribute(AuthFilter.ATTR_USER);
        AppUser user = userRepository.findById(id)
                .orElseThrow(() -> new BizException(404, "账号不存在：" + id));
        if (user.isSuper()) {
            throw new BizException(403, "超级管理员账号不允许删除");
        }
        if (user.isAdmin() && (current == null || !current.isSuper())) {
            throw new BizException(403, "管理者账号只能由超级管理员删除");
        }
        if (current != null && current.getId() != null && current.getId().equals(user.getId())) {
            throw new BizException(400, "不能删除当前登录的账号");
        }
        userRepository.delete(user);
        return ApiResponse.ok("已删除账号 " + user.getUsername());
    }

    private Map<String, Object> view(AppUser user) {
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("id", user.getId());
        view.put("username", user.getUsername());
        view.put("name", user.getName());
        view.put("role", user.getRole());
        view.put("subjects", AuthService.parseSubjects(user.getSubjects()));
        view.put("enabled", user.getEnabled());
        view.put("createdAt", user.getCreatedAt());
        view.put("lastLoginAt", user.getLastLoginAt());
        return view;
    }

    private String str(Object value) {
        return value == null ? "" : String.valueOf(value).trim();
    }

    /** 学号字段：新前端传 studentNo，老前端传 phone，都按学号处理 */
    private String studentNo(Map<String, Object> body) {
        Object value = body.get("studentNo") != null ? body.get("studentNo") : body.get("phone");
        return str(value);
    }

    private List<String> list(Object value) {
        List<String> items = new ArrayList<>();
        if (value instanceof List<?> list) {
            for (Object item : list) {
                if (item != null && !String.valueOf(item).isBlank()) {
                    items.add(String.valueOf(item).trim());
                }
            }
        } else if (value != null) {
            items.addAll(AuthService.parseSubjects(String.valueOf(value)));
        }
        return items;
    }

    private List<Long> longList(Object value) {
        List<Long> ids = new ArrayList<>();
        if (value instanceof List<?> list) {
            for (Object item : list) {
                try {
                    ids.add(Long.valueOf(String.valueOf(item).trim()));
                } catch (NumberFormatException ignored) {
                    // 非法 id 直接忽略
                }
            }
        }
        return ids;
    }
}
