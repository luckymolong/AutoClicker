package com.autoclick.app.engine.adb.shizuku;

import android.os.IBinder;

/**
 * 主进程 ↔ Shizuku 用户服务之间的命令接口（手工实现，无需 aidl 编译步骤）。
 *
 * <p>Shizuku 会以 ADB（shell）UID 启动一个独立的用户服务进程；该进程里的
 * 普通 ProcessBuilder 即拥有 ADB 权限。主进程通过本接口把命令转发过去。</p>
 */
public interface IShizukuCommandService {

    String DESCRIPTOR = "com.autoclick.app.engine.adb.shizuku.IShizukuCommandService";

    /** 下发一条 shell 命令（写入用户服务的常驻 shell）。 */
    boolean exec(String command);

    /** 用户服务的常驻 shell 是否可用。 */
    boolean isReady();

    /** 用户服务最近一次错误。 */
    String getLastError();
}
