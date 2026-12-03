package com.tablehub.repo;

import com.tablehub.domain.TableAsset;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;

import java.util.Optional;

public interface AssetRepository extends JpaRepository<TableAsset, Long>, JpaSpecificationExecutor<TableAsset> {

    Optional<TableAsset> findFirstBySha256AndStatusOrderByIdAsc(String sha256, String status);

    Optional<TableAsset> findFirstBySha256OrderByStatusAscIdAsc(String sha256);

    long countByStatus(String status);
}
