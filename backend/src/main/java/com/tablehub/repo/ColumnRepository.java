package com.tablehub.repo;

import com.tablehub.domain.ColumnMeta;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Collection;
import java.util.List;

public interface ColumnRepository extends JpaRepository<ColumnMeta, Long> {

    List<ColumnMeta> findBySheetIdOrderByColIndexAsc(Long sheetId);

    List<ColumnMeta> findBySheetIdInOrderBySheetIdAscColIndexAsc(Collection<Long> sheetIds);

    void deleteBySheetIdIn(Collection<Long> sheetIds);
}
