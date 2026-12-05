package com.autoclick.app.engine.adb;

import java.io.IOException;

/** ADB 认证失败（adbkey 未授权、未导入等）。 */
public class AdbAuthException extends IOException {

    private static final long serialVersionUID = 1L;

    public AdbAuthException(String message) {
        super(message);
    }

    public AdbAuthException(String message, Throwable cause) {
        super(message, cause);
    }
}
