package com.coderithm.app.ingestion.repository;

import com.coderithm.app.ingestion.domain.CodeChunk;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface CodeChunkRepository extends JpaRepository<CodeChunk, UUID> {

    Optional<CodeChunk> findByIdAndRepoId(UUID id, UUID repoId);

    List<CodeChunk> findAllByRepoIdOrderByFilePathAscStartLineAsc(UUID repoId);

    List<CodeChunk> findAllByRepoIdAndFilePathOrderByStartLineAsc(UUID repoId, String filePath);

    long countByRepoId(UUID repoId);

    void deleteAllByRepoId(UUID repoId);

    void deleteAllByRepoIdAndFilePath(UUID repoId, String filePath);
}
