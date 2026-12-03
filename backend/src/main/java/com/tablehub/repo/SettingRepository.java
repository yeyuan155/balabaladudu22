package com.tablehub.repo;

import com.tablehub.domain.Setting;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;

public interface SettingRepository extends JpaRepository<Setting, Long> {

    Optional<Setting> findByCfgKey(String cfgKey);
}
