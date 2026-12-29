package com.coderithm.app.embedding.service;

import com.coderithm.app.common.exception.ConflictException;

public class IncompatibleEmbeddingModelException extends ConflictException {

    public IncompatibleEmbeddingModelException(String message) {
        super(message);
    }
}
