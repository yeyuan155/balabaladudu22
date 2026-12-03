package com.tablehub.repo;

import com.tablehub.domain.SubjectItem;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface SubjectRepository extends JpaRepository<SubjectItem, Long> {

    boolean existsByName(String name);

    SubjectItem findFirstByName(String name);

    List<SubjectItem> findByEnabledTrueOrderByNameAsc();

    Page<SubjectItem> findByNameContainingIgnoreCase(String keyword, Pageable pageable);

    List<SubjectItem> findByOrderByNameAsc();
}
