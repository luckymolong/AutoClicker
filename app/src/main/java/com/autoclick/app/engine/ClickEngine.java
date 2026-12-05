package com.autoclick.app.engine;

import android.content.Context;

import com.autoclick.app.model.ClickAction;

/** 点击注入引擎统一接口。 */
public interface ClickEngine {

    String id();

    String label();

    /** 当前是否可用（不会阻塞主线程的快速判断）。 */
    boolean isAvailable(Context context);

    /** 人类可读的状态描述。 */
    String statusText(Context context);

    /**
     * 执行一个动作。
     *
     * @param action         动作
     * @param randomOffsetPx 点击坐标随机偏移半径（像素）
     * @return 是否成功下发/执行；失败时引擎内部记录错误原因
     */
    boolean dispatch(ClickAction action, int randomOffsetPx);

    /** 释放资源（Root shell / ADB 连接等）。 */
    void release();
}
