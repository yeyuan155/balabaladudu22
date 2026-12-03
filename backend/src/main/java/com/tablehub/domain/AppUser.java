package com.tablehub.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.LocalDateTime;

/**
 * 账号：使用者的 username 就是学号（管理者是系统账号）；role 为 SUPER（超级管理员）/
 * ADMIN（管理者）/ USER（使用者）。超级管理员拥有全部权限，但不出现在账号列表里。
 */
@Entity
@Table(name = "t_app_user")
public class AppUser {

    public static final String ROLE_SUPER = "SUPER";
    public static final String ROLE_ADMIN = "ADMIN";
    public static final String ROLE_USER = "USER";

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, length = 64)
    private String username;

    @Column(length = 64)
    private String name;

    @Column(name = "password_hash", nullable = false, length = 255)
    private String passwordHash;

    @Column(nullable = false, length = 16)
    private String role = ROLE_USER;

    /** 使用者可查询的学科（名称，仅展示）；管理者为 null 表示全部 */
    @Column(length = 255)
    private String subjects;

    /** 使用者可查询的学科 ID（科目库主键，逗号分隔），授权一律按这一列算 */
    @Column(name = "subject_ids", length = 1000)
    private String subjectIds;

    @Column
    private Boolean enabled = Boolean.TRUE;

    @Column(name = "created_at")
    private LocalDateTime createdAt = LocalDateTime.now();

    @Column(name = "last_login_at")
    private LocalDateTime lastLoginAt;

    /** 令牌版本：改密码/重置密码时 +1，旧令牌立即失效（令牌里带版本号） */
    @Column(name = "token_version")
    private Integer tokenVersion = 0;

    public Long getId() {
        return id;
    }

    public void setId(Long id) {
        this.id = id;
    }

    public String getUsername() {
        return username;
    }

    public void setUsername(String username) {
        this.username = username;
    }

    public String getName() {
        return name;
    }

    public void setName(String name) {
        this.name = name;
    }

    public String getPasswordHash() {
        return passwordHash;
    }

    public void setPasswordHash(String passwordHash) {
        this.passwordHash = passwordHash;
    }

    public String getRole() {
        return role;
    }

    public void setRole(String role) {
        this.role = role;
    }

    public String getSubjects() {
        return subjects;
    }

    public void setSubjects(String subjects) {
        this.subjects = subjects;
    }

    public String getSubjectIds() {
        return subjectIds;
    }

    public void setSubjectIds(String subjectIds) {
        this.subjectIds = subjectIds;
    }

    public Boolean getEnabled() {
        return enabled;
    }

    public void setEnabled(Boolean enabled) {
        this.enabled = enabled;
    }

    public LocalDateTime getCreatedAt() {
        return createdAt;
    }

    public void setCreatedAt(LocalDateTime createdAt) {
        this.createdAt = createdAt;
    }

    public LocalDateTime getLastLoginAt() {
        return lastLoginAt;
    }

    public void setLastLoginAt(LocalDateTime lastLoginAt) {
        this.lastLoginAt = lastLoginAt;
    }

    public Integer getTokenVersion() {
        return tokenVersion == null ? 0 : tokenVersion;
    }

    public void setTokenVersion(Integer tokenVersion) {
        this.tokenVersion = tokenVersion;
    }

    /** 令牌版本 +1：让已经发出去的旧令牌失效 */
    public void bumpTokenVersion() {
        this.tokenVersion = getTokenVersion() + 1;
    }

    /** 管理者权限（含超级管理员）：表格库、账号、信息库、科目库全部可用，学科不设限 */
    public boolean isAdmin() {
        return ROLE_ADMIN.equals(role) || ROLE_SUPER.equals(role);
    }

    /** 超级管理员：可以管理管理者与使用者，不在账号列表里展示 */
    public boolean isSuper() {
        return ROLE_SUPER.equals(role);
    }
}
