package com.opspilot.shared.api;

/** 资源不存在异常；由统一异常处理器转换为安全的 404 响应。 */
public class ResourceNotFoundException extends RuntimeException {

    public ResourceNotFoundException(String message) {
        super(message);
    }
}
