package com.panora.gate.fortress.dto;

import lombok.Data;

import java.util.List;

/** 从资产服务注册堡垒机资产。 */
@Data
public class FortressAssetRegisterRequest {
    private List<String> assetIds;
}
