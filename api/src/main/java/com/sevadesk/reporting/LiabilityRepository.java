package com.sevadesk.reporting;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.UUID;

interface LiabilityRepository extends JpaRepository<Liability, UUID> {}
