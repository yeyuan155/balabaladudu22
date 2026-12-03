package com.tablehub.repo;

import com.tablehub.domain.RosterEntry;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;

public interface RosterRepository extends JpaRepository<RosterEntry, Long> {

    /** 关键词（姓名 / 学号）+ 科目过滤，两者都可为空 */
    @Query("""
            select r from RosterEntry r
            where (:subject is null or r.subjects like concat('%', :subject, '%'))
              and (:kw is null
                   or lower(r.name) like lower(concat('%', :kw, '%'))
                   or lower(r.studentNo) like lower(concat('%', :kw, '%')))
            """)
    Page<RosterEntry> search(@Param("kw") String keyword, @Param("subject") String subject, Pageable pageable);

    Optional<RosterEntry> findFirstByNameAndStudentNo(String name, String studentNo);

    Optional<RosterEntry> findFirstByStudentNo(String studentNo);

    boolean existsByNameAndStudentNo(String name, String studentNo);

    boolean existsByStudentNo(String studentNo);

    boolean existsByStudentNoAndIdNot(String studentNo, Long id);

    int countByNameAndStudentNo(String name, String studentNo);

    Page<RosterEntry> findByNameContainingIgnoreCaseOrStudentNoContaining(String name, String studentNo,
                                                                          Pageable pageable);

    Page<RosterEntry> findAll(Pageable pageable);

    List<RosterEntry> findTop200ByOrderByIdDesc();

    /** 还没设置密码（未激活）的人：批量发激活码用 */
    List<RosterEntry> findByPasswordHashIsNull();
}
