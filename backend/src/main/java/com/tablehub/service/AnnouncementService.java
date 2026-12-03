package com.tablehub.service;

import com.tablehub.common.BizException;
import com.tablehub.domain.AppUser;
import com.tablehub.domain.Setting;
import com.tablehub.repo.SettingRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 登录公告：超级管理员编写，所有账号登录后弹窗展示。
 * 内容存在 t_setting 里（key = announcement），清空即等同于关闭公告。
 */
@Service
public class AnnouncementService {

    private static final String KEY = "announcement";
    private static final int MAX_LENGTH = 4000;

    private static final String DEFAULT_TEXT = """
            本平台所有试卷资料均整理自网络公开资源。若相关内容涉及版权争议，请及时联系我方工作人员处理。
            本资料仅限个人学习、复习使用，请勿私自传播或挪作其他商业用途。
            官方联系QQ：1841428898""";

    private final SettingRepository settingRepository;

    public AnnouncementService(SettingRepository settingRepository) {
        this.settingRepository = settingRepository;
    }

    public Map<String, Object> get() {
        Setting setting = settingRepository.findByCfgKey(KEY).orElse(null);
        if (setting == null) {
            // 首次启动写入默认公告，超级管理员之后可以随时改
            setting = new Setting();
            setting.setCfgKey(KEY);
            setting.setCfgValue(DEFAULT_TEXT);
            setting.setUpdatedBy("system");
            setting.setUpdatedAt(LocalDateTime.now());
            setting = settingRepository.save(setting);
        }
        return view(setting);
    }

    @Transactional
    public Map<String, Object> update(String content, AppUser current) {
        if (current == null || !current.isSuper()) {
            throw new BizException(403, "公告只能由超级管理员编写");
        }
        String text = content == null ? "" : content.replace("\r\n", "\n").trim();
        if (text.length() > MAX_LENGTH) {
            throw new BizException(400, "公告最多 " + MAX_LENGTH + " 个字");
        }
        Setting setting = settingRepository.findByCfgKey(KEY).orElseGet(() -> {
            Setting created = new Setting();
            created.setCfgKey(KEY);
            return created;
        });
        setting.setCfgValue(text);
        setting.setUpdatedBy(current.getUsername());
        setting.setUpdatedAt(LocalDateTime.now());
        settingRepository.save(setting);
        return view(setting);
    }

    private Map<String, Object> view(Setting setting) {
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("content", setting.getCfgValue() == null ? "" : setting.getCfgValue());
        view.put("updatedAt", setting.getUpdatedAt());
        view.put("updatedBy", setting.getUpdatedBy());
        return view;
    }
}
