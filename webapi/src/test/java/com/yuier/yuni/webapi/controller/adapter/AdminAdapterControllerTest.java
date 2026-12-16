package com.yuier.yuni.webapi.controller.adapter;

import com.yuier.yuni.engine.adapter.AdapterInstanceSpec;
import com.yuier.yuni.engine.adapter.AdapterOperationException;
import com.yuier.yuni.engine.adapter.AdapterSupervisor;
import com.yuier.yuni.webapi.dto.Result;
import com.yuier.yuni.webapi.dto.adapter.AdapterActionRequest;
import com.yuier.yuni.webapi.dto.adapter.AdapterInstanceRequest;
import com.yuier.yuni.webapi.dto.adapter.AdapterUpdateRequest;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class AdminAdapterControllerTest {

    @Test
    void translatesManagementRequestsAndKeepsSecretsOutOfResponses() {
        AdapterSupervisor supervisor = mock(AdapterSupervisor.class);
        AdminAdapterController controller = new AdminAdapterController(supervisor);

        Result<?> invalid = controller.add(new AdapterInstanceRequest(" ", "onebot", "10001", Map.of()));
        assertEquals(400, invalid.getCode());
        verify(supervisor, never()).add(any());

        controller.add(new AdapterInstanceRequest("second", "onebot", "10002",
                Map.of("url", "ws://127.0.0.1:1", "token", "secret")));
        ArgumentCaptor<AdapterInstanceSpec> spec = ArgumentCaptor.forClass(AdapterInstanceSpec.class);
        verify(supervisor).add(spec.capture());
        assertEquals("second", spec.getValue().instanceId());
        assertEquals("onebot", spec.getValue().protocolType());
        assertEquals("10002", spec.getValue().botKey().botId());
        assertEquals("secret", spec.getValue().configuration().get("token"));

        Result<?> missingRevision = controller.update(new AdapterUpdateRequest("second", null, Map.of("token", "new")));
        assertEquals(400, missingRevision.getCode());

        when(supervisor.updateConfiguration("second", Map.of("token", "new"), 3L))
                .thenThrow(new AdapterOperationException("candidate failed"));
        Result<?> failedUpdate = controller.update(new AdapterUpdateRequest("second", 3L, Map.of("token", "new")));
        assertEquals(400, failedUpdate.getCode());
        assertEquals("candidate failed", failedUpdate.getMessage());
        assertNull(failedUpdate.getData());

        when(supervisor.stop("second")).thenReturn(null);
        assertEquals(200, controller.stop(new AdapterActionRequest("second")).getCode());
        verify(supervisor).stop("second");

        Result<?> deleted = controller.delete(new AdapterActionRequest("second"));
        assertEquals(200, deleted.getCode());
        verify(supervisor).delete("second");
    }
}
