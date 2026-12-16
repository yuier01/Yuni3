package com.yuier.yuni.webapi.controller.adapter;

import com.yuier.yuni.core.bot.BotKey;
import com.yuier.yuni.engine.adapter.AdapterInstanceSpec;
import com.yuier.yuni.engine.adapter.AdapterOperationException;
import com.yuier.yuni.engine.adapter.AdapterSupervisor;
import com.yuier.yuni.webapi.dto.Result;
import com.yuier.yuni.webapi.dto.adapter.AdapterActionRequest;
import com.yuier.yuni.webapi.dto.adapter.AdapterInstanceRequest;
import com.yuier.yuni.webapi.dto.adapter.AdapterUpdateRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * 适配器运行实例管理接口。
 *
 * <p>接口只返回状态，不回显实例配置中的令牌。实例期望配置由编排器持久化到
 * 受控的数据目录，重启后会按保存的启用意图恢复。</p>
 */
@RestController
@RequestMapping("/admin/adapter")
@RequiredArgsConstructor
public class AdminAdapterController {

    private final AdapterSupervisor adapterSupervisor;

    @PostMapping("/list")
    public Result<?> list() {
        return Result.ok(adapterSupervisor.list());
    }

    @PostMapping("/status")
    public Result<?> status(@RequestBody AdapterActionRequest request) {
        if (blank(request.instanceId())) {
            return Result.fail(400, "实例ID不能为空");
        }
        try {
            return Result.ok(adapterSupervisor.statusOf(request.instanceId()));
        } catch (AdapterOperationException e) {
            return Result.fail(404, e.getMessage());
        }
    }

    @PostMapping("/add")
    public Result<?> add(@RequestBody AdapterInstanceRequest request) {
        if (blank(request.instanceId()) || blank(request.protocolType()) || blank(request.botId())) {
            return Result.fail(400, "实例ID、协议类型和机器人账号不能为空");
        }
        try {
            AdapterInstanceSpec spec = new AdapterInstanceSpec(request.instanceId(), request.protocolType(),
                    BotKey.of(request.protocolType(), request.botId()),
                    request.configuration() == null ? Map.of() : request.configuration());
            return Result.ok(adapterSupervisor.add(spec));
        } catch (IllegalArgumentException | AdapterOperationException e) {
            return Result.fail(400, e.getMessage());
        }
    }

    @PostMapping("/update")
    public Result<?> update(@RequestBody AdapterUpdateRequest request) {
        if (blank(request.instanceId()) || request.configuration() == null
                || request.expectedRevision() == null || request.expectedRevision() <= 0) {
            return Result.fail(400, "实例ID、期望修订号和配置不能为空");
        }
        try {
            return Result.ok(adapterSupervisor.updateConfiguration(request.instanceId(),
                    request.configuration(), request.expectedRevision()));
        } catch (IllegalArgumentException | AdapterOperationException e) {
            return Result.fail(400, e.getMessage());
        }
    }

    @PostMapping("/start")
    public Result<?> start(@RequestBody AdapterActionRequest request) {
        if (blank(request.instanceId())) {
            return Result.fail(400, "实例ID不能为空");
        }
        try {
            return Result.ok(adapterSupervisor.start(request.instanceId()));
        } catch (IllegalArgumentException | AdapterOperationException e) {
            return Result.fail(400, e.getMessage());
        }
    }

    @PostMapping("/stop")
    public Result<?> stop(@RequestBody AdapterActionRequest request) {
        if (blank(request.instanceId())) {
            return Result.fail(400, "实例ID不能为空");
        }
        try {
            return Result.ok(adapterSupervisor.stop(request.instanceId()));
        } catch (IllegalArgumentException | AdapterOperationException e) {
            return Result.fail(400, e.getMessage());
        }
    }

    @PostMapping("/delete")
    public Result<?> delete(@RequestBody AdapterActionRequest request) {
        if (blank(request.instanceId())) {
            return Result.fail(400, "实例ID不能为空");
        }
        try {
            adapterSupervisor.delete(request.instanceId());
            return Result.ok(null, "适配器实例已删除");
        } catch (IllegalArgumentException | AdapterOperationException e) {
            return Result.fail(404, e.getMessage());
        }
    }

    private static boolean blank(String value) {
        return value == null || value.isBlank();
    }
}
