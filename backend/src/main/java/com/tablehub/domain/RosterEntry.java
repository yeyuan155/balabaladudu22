package com.tablehub.domain;

import com.fasterxml.jackson.annotation.JsonIgnore;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.LocalDateTime;

/**
 * 人员信息库：注册时校验"姓名 + 学号"是否对得上；所属机构只做档案展示，与注册、学科都无关。
 */
@Entity
@Table(name = "t_roster")
public class RosterEntry {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, length = 64)
    private String name;

    /** 学号：注册时直接作为登录账号 */
    @Column(name = "student_no", nullable = false, length = 32)
    private String studentNo;

    /** 所属机构：仅档案信息，注册时不参与校验 */
    @Column(length = 128)
    private String org;

    @Column(length = 255)
    private String subjects;

    /** 学科 ID（科目库主键，逗号分隔）：授权按 ID 走，名称只用于展示与筛选 */
    @Column(name = "subject_ids", length = 1000)
    private String subjectIds;

    @Column(length = 255)
    private String remark;

    /**
     * 学生身份校验（password 模式）：本人密码的哈希。
     * 为空表示"还没激活"，必须用管理者发的激活码设置密码后才能登录。
     */
    @JsonIgnore
    @Column(name = "password_hash", length = 255)
    private String passwordHash;

    /** 一次性激活码的哈希（明文只在生成时返回一次，库里不存明文） */
    @JsonIgnore
    @Column(name = "activation_hash", length = 255)
    private String activationHash;

    /** 激活码过期时间（默认 7 天） */
    @Column(name = "activation_expires_at")
    private LocalDateTime activationExpiresAt;

    /** 首次激活时间 */
    @Column(name = "activated_at")
    private LocalDateTime activatedAt;

    @Column(name = "created_at")
    private LocalDateTime createdAt = LocalDateTime.now();

    @Column(name = "updated_at")
    private LocalDateTime updatedAt = LocalDateTime.now();

    public Long getId() {
        return id;
    }

    public void setId(Long id) {
        this.id = id;
    }

    public String getName() {
        return name;
    }

    public void setName(String name) {
        this.name = name;
    }

    public String getStudentNo() {
        return studentNo;
    }

    public void setStudentNo(String studentNo) {
        this.studentNo = studentNo;
    }

    public String getSubjects() {
        return subjects;
    }

    public String getOrg() {
        return org;
    }

    public void setOrg(String org) {
        this.org = org;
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

    public String getRemark() {
        return remark;
    }

    public void setRemark(String remark) {
        this.remark = remark;
    }

    public String getPasswordHash() {
        return passwordHash;
    }

    public void setPasswordHash(String passwordHash) {
        this.passwordHash = passwordHash;
    }

    public String getActivationHash() {
        return activationHash;
    }

    public void setActivationHash(String activationHash) {
        this.activationHash = activationHash;
    }

    public LocalDateTime getActivationExpiresAt() {
        return activationExpiresAt;
    }

    public void setActivationExpiresAt(LocalDateTime activationExpiresAt) {
        this.activationExpiresAt = activationExpiresAt;
    }

    public LocalDateTime getActivatedAt() {
        return activatedAt;
    }

    public void setActivatedAt(LocalDateTime activatedAt) {
        this.activatedAt = activatedAt;
    }

    /** 已设置密码 = 已激活 */
    public boolean isActivated() {
        return passwordHash != null && !passwordHash.isBlank();
    }

    public LocalDateTime getCreatedAt() {
        return createdAt;
    }

    public void setCreatedAt(LocalDateTime createdAt) {
        this.createdAt = createdAt;
    }

    public LocalDateTime getUpdatedAt() {
        return updatedAt;
    }

    public void setUpdatedAt(LocalDateTime updatedAt) {
        this.updatedAt = updatedAt;
    }
}
