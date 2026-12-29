package com.coderithm.app.agent.service;

public class McpIntegrationException extends RuntimeException {

    public McpIntegrationException(String message) {
        super(message);
    }

    public McpIntegrationException(String message, Throwable cause) {
        super(message, cause);
    }
}
