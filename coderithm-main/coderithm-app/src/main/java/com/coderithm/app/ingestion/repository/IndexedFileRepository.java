package com.coderithm.app.ingestion.repository;

import com.coderithm.app.ingestion.domain.IndexedFile;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.UUID;

public interface IndexedFileRepository extends JpaRepository<IndexedFile, UUID> {

    List<IndexedFile> findAllByRepoId(UUID repoId);

    void deleteAllByRepoId(UUID repoId);

    void deleteByRepoIdAndFilePath(UUID repoId, String filePath);
}
