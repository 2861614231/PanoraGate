package com.panora.gate.fortress.spi;

import com.panora.gate.fortress.domain.BusFortressClientToolVersion;
import com.panora.gate.fortress.domain.BusFortressUserTool;
import com.panora.gate.common.core.domain.entity.SysDictData;

import java.util.List;

/**
 * 客户端工具注册契约（spi 层）。
 * 协议模块（fortress-protocol-*）通过本接口核对工具版本与用户工具，实现由 core 提供。
 */
public interface IBusFortressClientToolService {
    List<SysDictData> selectToolCatalog();

    List<BusFortressClientToolVersion> selectVersionList(BusFortressClientToolVersion filter);

    BusFortressClientToolVersion selectVersionById(String id);

    int insertVersion(BusFortressClientToolVersion version);

    int updateVersion(BusFortressClientToolVersion version);

    int deleteVersionsByIds(String[] ids);

    List<BusFortressUserTool> selectMyTools(Long userId);

    int saveMyTool(Long userId, BusFortressUserTool userTool);

    int deleteMyTool(Long userId, String toolVersionId);
}