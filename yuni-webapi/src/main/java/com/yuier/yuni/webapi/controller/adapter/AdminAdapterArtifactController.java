package com.yuier.yuni.webapi.controller.adapter;

import com.yuier.yuni.engine.adapter.AdapterOperationException;
import com.yuier.yuni.engine.adapter.AdapterSupervisor;
import com.yuier.yuni.engine.adapter.artifact.AdapterArtifactRegistry;
import com.yuier.yuni.webapi.dto.Result;
import com.yuier.yuni.webapi.dto.adapter.AdapterArtifactActionRequest;
import com.yuier.yuni.webapi.dto.adapter.AdapterArtifactInstallRequest;
import com.yuier.yuni.webapi.dto.adapter.AdapterBuiltinRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;

/**
 * 适配器实现制品管理：安装、列出、激活、回滚（激活旧版本）和卸载。
 * 激活只影响之后创建的新代际，已有实例不会被隐式重建。
 */
@RestController
@RequestMapping("/admin/adapter/artifact")
@RequiredArgsConstructor
public class AdminAdapterArtifactController {

    private static final int MAX_JAR_BYTES = 64 * 1024 * 1024;

    private final AdapterArtifactRegistry registry;
    private final AdapterSupervisor supervisor;

    @PostMapping("/list")
    public Result<?> list() {
        return Result.ok(registry.list());
    }

    /**
     * 安装 base64 编码的适配器 jar。清单位于 META-INF/yuni-adapter-provider.json。
     */
    @PostMapping("/install")
    public Result<?> install(@RequestBody AdapterArtifactInstallRequest request) {
        if (request.jarBase64() == null || request.jarBase64().isBlank()) {
            return Result.fail(400, "jar_base64 不能为空");
        }
        Path temp = null;
        try {
            byte[] bytes = Base64.getDecoder().decode(request.jarBase64());
            if (bytes.length == 0 || bytes.length > MAX_JAR_BYTES) {
                return Result.fail(400, "制品大小非法");
            }
            temp = Files.createTempFile("yuni-adapter-upload-", ".jar");
            Files.write(temp, bytes);
            return Result.ok(registry.install(temp));
        } catch (IllegalArgumentException e) {
            return Result.fail(400, "jar_base64 或清单非法: " + e.getMessage());
        } catch (IOException e) {
            return Result.fail(500, "读取上传制品失败: " + e.getMessage());
        } catch (AdapterOperationException e) {
            return Result.fail(400, e.getMessage());
        } finally {
            if (temp != null) {
                try {
                    Files.deleteIfExists(temp);
                } catch (IOException ignored) {
                }
            }
        }
    }

    @PostMapping("/activate")
    public Result<?> activate(@RequestBody AdapterArtifactActionRequest request) {
        if (blank(request.digest())) {
            return Result.fail(400, "digest 不能为空");
        }
        try {
            return Result.ok(registry.activate(request.digest()), "已激活，新代际生效");
        } catch (AdapterOperationException e) {
            return Result.fail(400, e.getMessage());
        }
    }

    @PostMapping("/use-builtin")
    public Result<?> useBuiltin(@RequestBody AdapterBuiltinRequest request) {
        if (blank(request.protocolType())) {
            return Result.fail(400, "protocol_type 不能为空");
        }
        try {
            registry.useBuiltin(request.protocolType());
            return Result.ok(null, "已切换到内置实现");
        } catch (AdapterOperationException e) {
            return Result.fail(400, e.getMessage());
        }
    }

    @PostMapping("/uninstall")
    public Result<?> uninstall(@RequestBody AdapterArtifactActionRequest request) {
        if (blank(request.digest())) {
            return Result.fail(400, "digest 不能为空");
        }
        try {
            registry.uninstall(request.digest(), supervisor::hasLiveInstances);
            return Result.ok(null, "适配器制品已卸载");
        } catch (AdapterOperationException e) {
            return Result.fail(400, e.getMessage());
        }
    }

    private static boolean blank(String value) {
        return value == null || value.isBlank();
    }
}
