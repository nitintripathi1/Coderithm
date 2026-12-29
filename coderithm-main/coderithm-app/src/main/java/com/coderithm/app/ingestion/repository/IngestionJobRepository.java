package com.coderithm.app.ingestion.repository;

import com.coderithm.app.ingestion.domain.IngestionJob;
import com.coderithm.app.ingestion.domain.IngestionJobStatus;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Collection;
import java.util.Optional;
import java.util.UUID;

public interface IngestionJobRepository extends JpaRepository<IngestionJob, UUID> {

    Optional<IngestionJob> findTopByRepoIdOrderByCreatedAtDesc(UUID repoId);

    boolean existsByRepoIdAndStatusIn(UUID repoId, Collection<IngestionJobStatus> statuses);
}
