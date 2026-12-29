package com.coderithm.app.ingestion.service;

import org.springframework.stereotype.Component;

public interface GitCloneTargetResolver {

    String resolveCloneUri(String registeredGithubUrl);

    @Component
    class DefaultGitCloneTargetResolver implements GitCloneTargetResolver {

        private final GitUrlValidator gitUrlValidator;

        public DefaultGitCloneTargetResolver(GitUrlValidator gitUrlValidator) {
            this.gitUrlValidator = gitUrlValidator;
        }

        @Override
        public String resolveCloneUri(String registeredGithubUrl) {
            return gitUrlValidator.validatePublicGithubUrl(registeredGithubUrl);
        }
    }
}
