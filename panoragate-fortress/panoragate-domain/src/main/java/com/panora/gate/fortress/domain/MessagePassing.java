package com.panora.gate.fortress.domain;

import lombok.Data;

@Data
public class MessagePassing {
    Integer code;//消息状态
    String data;//数据/ConnectionInfo
    String message;//提示
    String type;//消息类型/login，command
}
