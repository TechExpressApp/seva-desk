package com.sevadesk.reporting;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.UUID;

interface FixedAssetRepository extends JpaRepository<FixedAsset, UUID> {

    List<FixedAsset> findAllByOrderByValueDescNameAsc();
}
