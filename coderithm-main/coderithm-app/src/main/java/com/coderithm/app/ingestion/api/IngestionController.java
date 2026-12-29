package com.coderithm.app.ingestion.api;

import com.coderithm.app.common.security.AuthenticatedUser;
import com.coderithm.app.ingestion.api.dto.IngestionJobResponse;
import com.coderithm.app.ingestion.service.IngestionService;
import com.coderithm.app.rag.service.RateLimitService;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

@RestController
@RequestMapping("/api/repos/{id}")
public class IngestionController {

    private final IngestionService ingestionService;
    private final RateLimitService rateLimitService;

    public IngestionController(IngestionService ingestionService, RateLimitService rateLimitService) {
        this.ingestionService = ingestionService;
        this.rateLimitService = rateLimitService;
    }

    @PostMapping("/ingest")
    public ResponseEntity<IngestionJobResponse> ingest(@AuthenticationPrincipal AuthenticatedUser currentUser,
                                                       @PathVariable UUID id) {
        rateLimitService.checkRateLimit(currentUser.userId());
        IngestionJobResponse job = ingestionService.startIngestion(id, currentUser.userId(), false);
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(job);
    }

    @GetMapping("/status")
    public ResponseEntity<IngestionJobResponse> getStatus(@AuthenticationPrincipal AuthenticatedUser currentUser,
                                                          @PathVariable UUID id) {
        return ResponseEntity.ok(ingestionService.getLatestStatus(id, currentUser.userId()));
    }

    @PostMapping("/reindex")
    public ResponseEntity<IngestionJobResponse> reindex(@AuthenticationPrincipal AuthenticatedUser currentUser,
                                                        @PathVariable UUID id) {
        rateLimitService.checkRateLimit(currentUser.userId());
        IngestionJobResponse job = ingestionService.startIngestion(id, currentUser.userId(), true);
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(job);
    }
}
