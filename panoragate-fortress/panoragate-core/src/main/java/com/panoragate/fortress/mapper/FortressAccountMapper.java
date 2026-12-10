package com.panoragate.fortress.mapper;

import com.panoragate.fortress.domain.BusFortressAccount;
import com.panoragate.fortress.dto.FortressAccountView;
import org.apache.ibatis.annotations.Param;
import java.util.List;

public interface FortressAccountMapper {
    List<FortressAccountView> views(String endpointId);
    List<FortressAccountView> viewsForAsset(String assetId);
    BusFortressAccount stored(String accountId);
    BusFortressAccount lockedStored(String accountId);
    int insert(BusFortressAccount account);
    int update(BusFortressAccount account);
    int delete(@Param("accountId") String accountId, @Param("endpointId") String endpointId);
}
