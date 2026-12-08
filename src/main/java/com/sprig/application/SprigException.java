package com.sprig.application;

/**
 * 业务层异常，封装可向界面反馈的错误原因并保留原始异常链。
 */
public class SprigException extends RuntimeException {

    public SprigException(String message) {
        super(message);
    }

    public SprigException(String message, Throwable cause) {
        super(message, cause);
    }
}
