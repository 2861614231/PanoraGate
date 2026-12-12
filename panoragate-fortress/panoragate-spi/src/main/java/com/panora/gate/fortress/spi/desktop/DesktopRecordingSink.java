package com.panora.gate.fortress.spi.desktop;

import java.io.IOException;

/** 桌面协议录像落盘契约；协议模块不感知本地文件、对象存储和数据库实现。 */
public interface DesktopRecordingSink {

    Recording open(DesktopRecordingRequest request) throws IOException;

    interface Recording {
        /**
         * 投递一帧已经编码的桌面更新。
         *
         * @return true 表示帧已接受，false 表示因容量或写入状态被丢弃
         */
        boolean recordFrame(long elapsedMillis, boolean keyframe, byte[] packet);

        void close();
    }
}
