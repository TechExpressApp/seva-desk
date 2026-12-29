package com.sevadesk.donors;

import java.util.UUID;

/** Published when many donors' totals may have changed at once (an import, loaded earlier totals, an archive). */
public record DonorTotalsChanged(UUID tenantId) {}
