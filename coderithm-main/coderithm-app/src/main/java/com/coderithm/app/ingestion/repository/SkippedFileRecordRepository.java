package com.coderithm.app.ingestion.repository;

import com.coderithm.app.ingestion.domain.SkippedFileRecord;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.UUID;

public interface SkippedFileRecordRepository extends JpaRepository<SkippedFileRecord, UUID> {

    List<SkippedFileRecord> findAllByJobIdOrderByFilePathAsc(UUID jobId);
}
