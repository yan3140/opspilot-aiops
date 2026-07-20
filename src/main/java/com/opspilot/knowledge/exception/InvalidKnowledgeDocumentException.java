package com.opspilot.knowledge.exception;

public class InvalidKnowledgeDocumentException extends RuntimeException {

    public InvalidKnowledgeDocumentException(String message) {
        super(message);
    }

    public InvalidKnowledgeDocumentException(String message, Throwable cause) {
        super(message, cause);
    }
}
