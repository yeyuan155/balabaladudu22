package com.tablehub.repo;

import com.tablehub.domain.SheetInfo;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface SheetRepository extends JpaRepository<SheetInfo, Long> {

    List<SheetInfo> findByAssetIdOrderBySheetIndexAsc(Long assetId);

    long countByAssetId(Long assetId);
}
