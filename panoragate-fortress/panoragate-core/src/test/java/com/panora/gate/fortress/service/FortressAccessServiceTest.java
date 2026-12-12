package com.panora.gate.fortress.service;

import com.panora.gate.fortress.model.FortressRequests.HostGroup;
import com.panora.gate.fortress.vo.AuthorizedConnectionTarget;
import org.junit.jupiter.api.Test;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.*;

class FortressAccessServiceTest {
    @Test void authorizedTargetGroupsIncludeAncestorsButNotSiblings() {
        var assets = mock(FortressAssetService.class);
        var service = new FortressAccessService(null, null, assets);
        var parent = new HostGroup("root", null, "生产");
        var child = new HostGroup("allowed", "root", "应用");
        var sibling = new HostGroup("other", "root", "无授权");
        when(assets.hostGroups()).thenReturn(List.of(parent, child, sibling));
        var target = new AuthorizedConnectionTarget();
        target.setAssetGroupId(child.id());
        assertEquals(List.of(parent, child), service.authorizedTargetGroups(List.of(target, target)));
    }

    @Test void emptyOrUngroupedTargetsDoNotReadGroupMetadata() {
        var assets = mock(FortressAssetService.class);
        var service = new FortressAccessService(null, null, assets);
        assertEquals(List.of(), service.authorizedTargetGroups(List.of(new AuthorizedConnectionTarget())));
        verifyNoInteractions(assets);
    }
}
