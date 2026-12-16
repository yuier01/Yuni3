package com.yuier.yuni.plugin.runtime.service;

import com.yuier.yuni.plugin.domain.entity.GroupPluginAbilityEntity;
import com.yuier.yuni.plugin.runtime.UserScopeStore;
import com.yuier.yuni.plugin.service.GroupPluginAbilityService;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class MybatisUserScopeStoreTest {
    @Test
    void storesGlobalFlagWithSentinelZeroCompatibleWithNotNullSchema() {
        GroupPluginAbilityService service = mock(GroupPluginAbilityService.class);
        MybatisUserScopeStore store = new MybatisUserScopeStore(service);
        store.save("steam/Steam", new UserScopeStore.UserScopeRecord(true, Set.of()));
        ArgumentCaptor<GroupPluginAbilityEntity> captor = ArgumentCaptor.forClass(GroupPluginAbilityEntity.class);
        verify(service).save(captor.capture());
        assertEquals(0L, captor.getValue().getGroupId());
        assertTrue(captor.getValue().getAbility());
        assertEquals("steam/Steam", captor.getValue().getPluginId());
    }

    @Test
    void loadsGlobalSentinelSeparatelyFromGroupExceptions() {
        GroupPluginAbilityService service = mock(GroupPluginAbilityService.class);
        GroupPluginAbilityEntity global = new GroupPluginAbilityEntity();
        global.setGroupId(0L); global.setPluginId("steam/Steam"); global.setAbility(true);
        GroupPluginAbilityEntity exception = new GroupPluginAbilityEntity();
        exception.setGroupId(123L); exception.setPluginId("steam/Steam"); exception.setAbility(false);
        when(service.list()).thenReturn(List.of(global, exception));
        Map<String, UserScopeStore.UserScopeRecord> result = new MybatisUserScopeStore(service).loadAll();
        assertEquals(Boolean.TRUE, result.get("steam/Steam").getGlobalEnabled());
        assertEquals(Set.of(123L), result.get("steam/Steam").getExceptionGroups());
    }
}
