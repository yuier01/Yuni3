package com.yuier.yuni.application.migration;

import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.output.MigrateResult;

/**
 * 独立执行 MySQL Schema 迁移，使用具有 DDL 权限的迁移账号。
 *
 * <p>应用运行账号只需要 DML；部署前执行本类或由受控启动环境开启 Flyway。
 * 参数来自环境变量，不明文写入命令历史。</p>
 */
public final class DatabaseMigrator {

    private DatabaseMigrator() {
    }

    public static void main(String[] args) {
        String host = env("MYSQL_HOST", "127.0.0.1");
        String port = env("MYSQL_PORT", "3306");
        String database = env("MYSQL_DATABASE", "yuni3");
        String url = "jdbc:mysql://" + host + ":" + port + "/" + database
                + "?useUnicode=true&characterEncoding=utf8&connectionTimeZone=Asia/Shanghai"
                + "&forceConnectionTimeZoneToSession=true&useSSL=false&allowPublicKeyRetrieval=true";
        String user = env("MYSQL_MIGRATOR_USERNAME", "yuni3_migrator");
        String password = System.getenv("MYSQL_MIGRATOR_PASSWORD");
        if (password == null || password.isBlank()) {
            throw new IllegalStateException("缺少 MYSQL_MIGRATOR_PASSWORD");
        }

        Flyway flyway = Flyway.configure()
                .dataSource(url, user, password)
                .locations("classpath:db/migration")
                .load();
        MigrateResult result = flyway.migrate();
        System.out.println("Flyway 迁移完成：执行 " + result.migrationsExecuted
                + " 个版本，当前版本 " + result.targetSchemaVersion);
    }

    private static String env(String name, String fallback) {
        String value = System.getenv(name);
        return value == null || value.isBlank() ? fallback : value;
    }
}
