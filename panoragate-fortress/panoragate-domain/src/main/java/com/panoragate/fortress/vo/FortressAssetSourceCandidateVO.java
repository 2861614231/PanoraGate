package com.panoragate.fortress.vo;

import com.panoragate.asset.model.FortressAssetSource;
import lombok.Data;

/** 带堡垒机注册状态的来源资产。 */
@Data
public class FortressAssetSourceCandidateVO {
    private FortressAssetSource source;
    private boolean registered;
    private String fortressAssetId;
    private String sourceStatus;
}
