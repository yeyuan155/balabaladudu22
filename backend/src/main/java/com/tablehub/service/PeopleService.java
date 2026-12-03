package com.tablehub.service;

import com.tablehub.common.BizException;
import com.tablehub.domain.AppUser;
import com.tablehub.domain.RosterEntry;
import com.tablehub.repo.RosterRepository;
import com.tablehub.repo.UserRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/**
 * 信息库 + 使用者账号合并成一张「人员」视图：
 * 一个人在信息库里登记过、又登录过，就是同一条记录（账号 = 学号）。
 * 列表、删除、批量启停都以这个合并视角为准，避免两处删除只删一半。
 */
@Service
public class PeopleService {

    private final RosterRepository rosterRepository;
    private final UserRepository userRepository;
    private final AuthService authService;
    private final RosterService rosterService;
    private final SubjectService subjectService;

    public PeopleService(RosterRepository rosterRepository, UserRepository userRepository, AuthService authService,
                         RosterService rosterService, SubjectService subjectService) {
        this.rosterRepository = rosterRepository;
        this.userRepository = userRepository;
        this.authService = authService;
        this.rosterService = rosterService;
        this.subjectService = subjectService;
    }

    /** 合并后的一行：信息库记录与账号可能只有一边存在 */
    public record Person(String key, Long rosterId, Long userId, String name, String username, String org,
                         List<String> subjects, String role, boolean enabled, boolean inRoster, boolean hasAccount,
                         LocalDateTime lastLoginAt, LocalDateTime updatedAt) {
    }

    public Map<String, Object> list(String keyword, String role, String subject, int page, int size) {
        List<Person> all = merge();
        String kw = keyword == null ? "" : keyword.trim().toLowerCase(Locale.ROOT);
        String roleFilter = role == null ? "" : role.trim().toUpperCase(Locale.ROOT);
        String subjectFilter = subject == null ? "" : subject.trim();

        List<Person> filtered = new ArrayList<>();
        for (Person person : all) {
            if (!roleFilter.isEmpty()) {
                if (!roleFilter.equalsIgnoreCase(person.role())) {
                    continue;
                }
            }
            if (!subjectFilter.isEmpty() && !person.subjects().contains(subjectFilter)) {
                continue;
            }
            if (!kw.isEmpty()) {
                String name = person.name() == null ? "" : person.name().toLowerCase(Locale.ROOT);
                String username = person.username() == null ? "" : person.username().toLowerCase(Locale.ROOT);
                String org = person.org() == null ? "" : person.org().toLowerCase(Locale.ROOT);
                if (!name.contains(kw) && !username.contains(kw) && !org.contains(kw)) {
                    continue;
                }
            }
            filtered.add(person);
        }

        int safeSize = Math.min(Math.max(size, 1), 200);
        int safePage = Math.max(page, 1);
        int from = (safePage - 1) * safeSize;
        int to = Math.min(from + safeSize, filtered.size());
        List<Person> pageRows = from >= filtered.size() ? List.of() : filtered.subList(from, to);

        Map<String, Object> view = new LinkedHashMap<>();
        view.put("total", filtered.size());
        view.put("page", safePage);
        view.put("size", safeSize);
        view.put("rows", pageRows);
        return view;
    }

    /** 全量合并：管理员在前，其次按最近登录/更新时间倒序，最后按学号 */
    private List<Person> merge() {
        Map<String, MutablePerson> map = new LinkedHashMap<>();
        for (RosterEntry entry : rosterRepository.findAll()) {
            String key = norm(entry.getStudentNo());
            if (key.isEmpty()) {
                continue;
            }
            MutablePerson person = map.computeIfAbsent(key, k -> new MutablePerson());
            person.rosterId = entry.getId();
            person.name = entry.getName();
            person.username = entry.getStudentNo();
            person.org = entry.getOrg();
            person.subjects = new ArrayList<>(AuthService.parseSubjects(entry.getSubjects()));
            person.updatedAt = entry.getUpdatedAt() != null ? entry.getUpdatedAt() : entry.getCreatedAt();
        }
        for (AppUser user : userRepository.findAllByOrderByIdAsc()) {
            if (user.isSuper()) {
                continue;
            }
            String key = norm(user.getUsername());
            if (key.isEmpty()) {
                continue;
            }
            MutablePerson person = map.computeIfAbsent(key, k -> new MutablePerson());
            person.userId = user.getId();
            if (person.username == null) {
                person.username = user.getUsername();
            }
            if (person.name == null || person.name.isBlank()) {
                person.name = user.getName();
            }
            if (person.subjects == null || person.subjects.isEmpty()) {
                person.subjects = new ArrayList<>(AuthService.parseSubjects(user.getSubjects()));
            }
            person.role = user.getRole();
            person.enabled = !Boolean.FALSE.equals(user.getEnabled());
            person.lastLoginAt = user.getLastLoginAt();
            if (person.updatedAt == null) {
                person.updatedAt = user.getCreatedAt();
            }
        }

        List<Person> people = new ArrayList<>();
        for (Map.Entry<String, MutablePerson> entry : map.entrySet()) {
            MutablePerson p = entry.getValue();
            String role = p.role == null ? AppUser.ROLE_USER : p.role;
            people.add(new Person(entry.getKey(), p.rosterId, p.userId,
                    p.name == null ? "" : p.name, p.username == null ? entry.getKey() : p.username,
                    p.org == null ? "" : p.org,
                    p.subjects == null ? List.of() : p.subjects,
                    role, p.enabled, p.rosterId != null, p.userId != null,
                    p.lastLoginAt, p.updatedAt));
        }
        people.sort(Comparator
                .comparingInt((Person p) -> AppUser.ROLE_ADMIN.equals(p.role()) ? 0 : 1)
                .thenComparing(Person::lastLoginAt, Comparator.nullsLast(Comparator.reverseOrder()))
                .thenComparing(Person::updatedAt, Comparator.nullsLast(Comparator.reverseOrder()))
                .thenComparing(Person::username));
        return people;
    }

    private static final class MutablePerson {
        Long rosterId;
        Long userId;
        String name;
        String username;
        String org;
        List<String> subjects;
        String role;
        boolean enabled = true;
        LocalDateTime lastLoginAt;
        LocalDateTime updatedAt;
    }

    // ---------------------------------------------------------------- 删 / 启停

    /** 删除一个人：账号与信息库登记一起删，避免删一半留下能登录的孤儿账号 */
    @Transactional
    public String delete(String key, AppUser current) {
        String username = requireKey(key);
        Optional<AppUser> user = userRepository.findByUsername(username);
        Optional<RosterEntry> roster = rosterRepository.findFirstByStudentNo(username);
        if (user.isEmpty() && roster.isEmpty()) {
            throw new BizException(404, "找不到这个学号：" + username);
        }
        if (user.isPresent()) {
            checkManageable(user.get(), current);
            userRepository.delete(user.get());
        }
        roster.ifPresent(entry -> rosterRepository.delete(entry));
        return username;
    }

    /**
     * 批量启停：停用未登录过的学号会顺手建一个停用账号，避免他第一次登录又变成可用；
     * 启用只对已有账号生效。批量删除与单条删除同一套规则。
     */
    @Transactional
    public Map<String, Object> batch(String action, List<String> keys, AppUser current) {
        String act = action == null ? "" : action.trim().toLowerCase(Locale.ROOT);
        if (!act.equals("enable") && !act.equals("disable") && !act.equals("delete")) {
            throw new BizException(400, "action 只能是 enable / disable / delete");
        }
        if (keys == null || keys.isEmpty()) {
            throw new BizException(400, "请先勾选要操作的人员");
        }
        int done = 0;
        int skipped = 0;
        for (String raw : keys) {
            String username = raw == null ? "" : raw.trim();
            if (username.isEmpty()) {
                skipped++;
                continue;
            }
            Optional<AppUser> userOpt = userRepository.findByUsername(username);
            Optional<RosterEntry> rosterOpt = rosterRepository.findFirstByStudentNo(username);
            if (userOpt.isEmpty() && rosterOpt.isEmpty()) {
                skipped++;
                continue;
            }
            if (userOpt.isPresent()) {
                AppUser user = userOpt.get();
                if (user.isSuper() || (user.isAdmin() && (current == null || !current.isSuper()))) {
                    skipped++;
                    continue;
                }
                if (current != null && current.getId() != null && current.getId().equals(user.getId())) {
                    skipped++;
                    continue;
                }
            }
            if (act.equals("delete")) {
                userOpt.ifPresent(userRepository::delete);
                rosterOpt.ifPresent(rosterRepository::delete);
                done++;
                continue;
            }
            boolean enabled = act.equals("enable");
            if (userOpt.isPresent()) {
                AppUser user = userOpt.get();
                user.setEnabled(enabled);
                userRepository.save(user);
                done++;
            } else if (enabled) {
                // 没账号就是还没登录过，本来就是可用状态
                done++;
            } else {
                createDisabledAccount(rosterOpt.get());
                done++;
            }
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("action", act);
        result.put("done", done);
        result.put("skipped", skipped);
        String verb = "delete".equals(act) ? "删除" : ("enable".equals(act) ? "启用" : "停用");
        result.put("message", "批量" + verb + "完成：成功 " + done + " 个，跳过 " + skipped + " 个");
        return result;
    }

    /** 调整角色：没有账号的先按信息库建一个使用者账号，再改角色 */
    @Transactional
    public void changeRole(String key, String role, AppUser current) {
        String username = requireKey(key);
        String target = role == null ? "" : role.trim().toUpperCase(Locale.ROOT);
        if (AppUser.ROLE_SUPER.equals(target)) {
            throw new BizException(403, "超级管理员账号不允许通过接口创建");
        }
        if (!AppUser.ROLE_ADMIN.equals(target) && !AppUser.ROLE_USER.equals(target)) {
            throw new BizException(400, "角色只能是 ADMIN 或 USER");
        }
        if (current == null || !current.isSuper()) {
            throw new BizException(403, "只有超级管理员可以调整角色");
        }
        AppUser user = userRepository.findByUsername(username).orElse(null);
        if (user == null) {
            user = createAccount(username, true);
        }
        if (user.getId() != null && current.getId() != null && current.getId().equals(user.getId())) {
            throw new BizException(400, "不能调整当前登录账号的角色");
        }
        user.setRole(target);
        userRepository.save(user);
    }

    private void createDisabledAccount(RosterEntry entry) {
        AppUser user = createAccount(entry.getStudentNo(), false);
        user.setEnabled(Boolean.FALSE);
        userRepository.save(user);
    }

    private AppUser createAccount(String username, boolean enabled) {
        RosterEntry entry = rosterRepository.findFirstByStudentNo(username)
                .orElseThrow(() -> new BizException(404, "找不到这个学号：" + username));
        AppUser user = new AppUser();
        user.setUsername(entry.getStudentNo());
        user.setName(entry.getName());
        user.setPasswordHash(authService.hashPassword(java.util.UUID.randomUUID().toString()));
        user.setRole(AppUser.ROLE_USER);
        user.setSubjects(entry.getSubjects());
        user.setSubjectIds(entry.getSubjectIds());
        user.setEnabled(enabled);
        return userRepository.save(user);
    }

    private void checkManageable(AppUser user, AppUser current) {
        if (user.isSuper()) {
            throw new BizException(403, "超级管理员账号不允许删除");
        }
        if (user.isAdmin() && (current == null || !current.isSuper())) {
            throw new BizException(403, "管理者账号只能由超级管理员删除");
        }
    }

    private String requireKey(String key) {
        String username = key == null ? "" : key.trim();
        if (username.isEmpty()) {
            throw new BizException(400, "学号不能为空");
        }
        return username;
    }

    private static String norm(String value) {
        return value == null ? "" : value.trim();
    }

    // ---------------------------------------------------------------- 新增 / 编辑

    /** 新增一个人：使用者只落信息库登记（首次登录自动建号），管理者直接建带密码的账号 */
    @Transactional
    public Map<String, Object> create(String name, String studentNo, String org, String subjects, String role,
                                      String password, AppUser current) {
        String target = role == null ? "" : role.trim().toUpperCase(Locale.ROOT);
        if (AppUser.ROLE_SUPER.equals(target)) {
            throw new BizException(403, "超级管理员账号不允许通过接口创建");
        }
        if (AppUser.ROLE_ADMIN.equals(target)) {
            if (current == null || !current.isSuper()) {
                throw new BizException(403, "只有超级管理员可以新增管理者账号");
            }
            String u = norm(studentNo);
            if (rosterRepository.existsByStudentNo(u)) {
                throw new BizException(400, "学号「" + u + "」已经是信息库里的人，直接在列表里把他设为管理者即可");
            }
            AppUser user = createAdminAccount(name, u, password);
            Map<String, Object> r = new LinkedHashMap<>();
            r.put("key", user.getUsername());
            r.put("message", "管理者账号已创建");
            return r;
        }
        RosterEntry entry = rosterService.create(name, studentNo, org, subjects);
        // 之前已经登录过（有孤儿账号）的人，顺手把账号上的姓名/学科对齐
        userRepository.findByUsername(entry.getStudentNo()).ifPresent(user -> syncAccount(user, entry));
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("key", entry.getStudentNo());
        r.put("message", "已加入人员名单，该学号首次登录时自动建号");
        return r;
    }

    /** 编辑一个人：信息库登记与关联账号的姓名/学科一起改，避免两边看的不一样 */
    @Transactional
    public Map<String, Object> update(String key, String name, String org, String subjects, AppUser current) {
        String username = requireKey(key);
        RosterEntry roster = rosterRepository.findFirstByStudentNo(username).orElse(null);
        AppUser user = userRepository.findByUsername(username).orElse(null);
        if (roster == null && user == null) {
            throw new BizException(404, "找不到这个学号：" + username);
        }
        String n = norm(name);
        if (n.isEmpty()) {
            throw new BizException(400, "姓名要填");
        }
        if (roster != null) {
            roster.setName(n);
            roster.setOrg(norm(org).isEmpty() ? null : norm(org));
            String normalized = normalizeSubjects(subjects);
            roster.setSubjects(normalized);
            roster.setSubjectIds(joinIds(subjectService.resolveIds(AuthService.parseSubjects(normalized))));
            roster.setUpdatedAt(LocalDateTime.now());
            rosterRepository.save(roster);
        }
        if (user != null) {
            if (user.isAdmin() && (current == null || !current.isSuper())) {
                throw new BizException(403, "管理者账号只能由超级管理员修改");
            }
            user.setName(n);
            if (!user.isAdmin()) {
                String normalized = normalizeSubjects(subjects);
                user.setSubjects(normalized);
                user.setSubjectIds(roster != null ? roster.getSubjectIds()
                        : joinIds(subjectService.resolveIds(AuthService.parseSubjects(normalized))));
            }
            userRepository.save(user);
        }
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("key", username);
        r.put("message", "已保存");
        return r;
    }

    private AppUser createAdminAccount(String name, String username, String password) {
        String n = norm(name);
        String u = norm(username);
        String p = password == null ? "" : password;
        if (n.isEmpty() || u.isEmpty()) {
            throw new BizException(400, "姓名和账号都要填");
        }
        if (!u.matches("^[A-Za-z0-9_-]{4,32}$")) {
            throw new BizException(400, "账号只能是 4–32 位字母、数字（可含 - 或 _）");
        }
        if (p.isEmpty()) {
            throw new BizException(400, "请给管理者设置密码");
        }
        if (userRepository.existsByUsername(u)) {
            throw new BizException(400, "账号 " + u + " 已经有了");
        }
        AppUser user = new AppUser();
        user.setUsername(u);
        user.setName(n);
        user.setPasswordHash(authService.hashPassword(p));
        user.setRole(AppUser.ROLE_ADMIN);
        user.setEnabled(Boolean.TRUE);
        return userRepository.save(user);
    }

    private void syncAccount(AppUser user, RosterEntry entry) {
        user.setName(entry.getName());
        if (!user.isAdmin()) {
            user.setSubjects(entry.getSubjects());
            user.setSubjectIds(entry.getSubjectIds());
        }
        userRepository.save(user);
    }

    private static String normalizeSubjects(String raw) {
        List<String> names = AuthService.parseSubjects(raw);
        return names.isEmpty() ? "" : String.join(",", names);
    }

    private static String joinIds(java.util.Collection<Long> ids) {
        return AuthService.joinIds(ids);
    }
}
