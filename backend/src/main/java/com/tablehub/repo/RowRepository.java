package com.tablehub.repo;

import com.tablehub.domain.TableRow;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Collection;
import java.util.List;

public interface RowRepository extends JpaRepository<TableRow, Long> {

    Page<TableRow> findBySheetIdOrderByRowNoAsc(Long sheetId, Pageable pageable);

    List<TableRow> findBySheetIdOrderByRowNoAsc(Long sheetId);

    long countBySheetId(Long sheetId);

    /** 某个行号之前有多少行，用于"打开表并定位到该行"时算页码。 */
    long countBySheetIdAndRowNoLessThan(Long sheetId, int rowNo);

    @Modifying
    @Query("delete from TableRow r where r.sheetId in :sheetIds")
    int deleteBySheetIds(@Param("sheetIds") Collection<Long> sheetIds);
}
