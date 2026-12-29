package com.coderithm.app.ingestion.service;

public interface GitRepositoryCloner {

    ClonedRepository clonePublicRepository(String githubUrl, String branch);
}
