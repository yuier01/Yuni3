# SQLite → MySQL 数据迁移

迁移分两步：**Flyway 先建立 MySQL Schema，Python 工具再导入一个 SQLite 一致性快照并做全字段校验**。不要使用仓库里的 `sql/*.sql` 作为目标结构或数据源。

> **生产已于 2026-12-31 完成切换。** 现行业务数据库是 MySQL，本工具保留用于历史快照归档、新部署机初始化或经批准的灾备重建；**不要对正在写入的在线 `yuni3` 运行 `--apply`/`--reset`**。切流实测（最终快照 129,048 条消息、全字段校验通过、切后首条新消息 id=129049）见工作区 `Notes/MySQL迁移/SQLite迁移MySQL开发记录.md`。

## 1. 准备

1. 确保独立 MySQL 已运行，并已用 `DatabaseMigrator`（或启动应用时启用 Flyway）执行 `db/migration/V1__baseline.sql`。
2. 在运行迁移的机器安装依赖：`python -m pip install -r deploy/migration/requirements.txt`。
3. 迁移账号使用 `yuni3_migrator`，密码只从环境变量 `MYSQL_MIGRATOR_PASSWORD` 或受保护文件 `--mysql-password-file` 读取。
4. 需要 Python 3.10+，使用官方 `PyMySQL` 驱动。

从源码执行 Schema 迁移：

```bash
mvn -q -f Yuni3/pom.xml -DskipTests install
export MYSQL_HOST=192.168.0.103 MYSQL_PORT=3306 MYSQL_DATABASE=yuni3
export MYSQL_MIGRATOR_PASSWORD="$(cat /path/to/protected/mysql-migrator.pass)"
mvn -q -f Yuni3/application/pom.xml org.codehaus.mojo:exec-maven-plugin:3.5.0:java \
  -Dexec.mainClass=com.yuier.yuni.application.migration.DatabaseMigrator \
  -Dexec.classpathScope=runtime
```

PowerShell 中用 `$env:MYSQL_MIGRATOR_PASSWORD = (Get-Content -Raw ...).Trim()` 设置同一变量。不要把密码放到命令行参数。

## 2. 取得一致性快照

源库在 Bot 运行时不能直接 `scp` 主文件。使用 SQLite `.backup` API 在开发主机生成临时一致快照，校验下载后的 SHA-256，再删除主机上的临时快照：

```bash
sqlite3 /srv/docker/yuni/data/yuni3.db ".backup '/tmp/yuni3-dev.db'"
sha256sum /tmp/yuni3-dev.db
scp <dev-host>:/tmp/yuni3-dev.db ./yuni3-dev.db
```

原始快照含真实 QQ 消息和绑定关系：只放在仓库外的受限目录，禁止提交或上传；报告只保留聚合信息。最终生产切换必须重新取快照，不能沿用开发/演练快照。

## 3. 预检、导入、复核

示例（占位路径需替换，密码文件权限仅当前用户可读）：

```bash
export PYTHONPATH=/path/to/python-deps
SNAP=/path/to/snapshot.db
PASSFILE=/path/to/protected/mysql-migrator.pass

# 只读预检：验证快照哈希、源/目标列、查看聚合统计
python deploy/migration/migrate_sqlite_to_mysql.py --sqlite "$SNAP" \
  --mysql-host 192.168.0.103 --mysql-user yuni3_migrator \
  --mysql-password-file "$PASSFILE" --mysql-database yuni3 \
  --expect-source-sha256 <sha256>

# 写入（要求目标业务表为空；--reset 会删除目标表现有数据，使用前确认目标）
python deploy/migration/migrate_sqlite_to_mysql.py --sqlite "$SNAP" \
  --mysql-host 192.168.0.103 --mysql-user yuni3_migrator \
  --mysql-password-file "$PASSFILE" --mysql-database yuni3 \
  --apply --reset --expect-source-sha256 <sha256> \
  --json-report /secure/path/migration-report.json

# 不写入，只比较已有目标
python deploy/migration/migrate_sqlite_to_mysql.py --sqlite "$SNAP" \
  --mysql-host 192.168.0.103 --mysql-user yuni3_migrator \
  --mysql-password-file "$PASSFILE" --mysql-database yuni3 \
  --verify-only --expect-source-sha256 <sha256>
```

脚本行为：

- 在一个 MySQL 事务中按原 `id` 导入 7 张表；自增起点取 `max(max(id)+1, sqlite_sequence+1)`，不会让已删除的 id 被复用。
- 行数、空值数量和所有字段的规范化 SHA-256 必须一致，否则回滚并退出非零；不打印消息正文、昵称、令牌或密码。
- 应用账号只有 DML，不能运行该迁移脚本；使用独立迁移账号。
- `--reset` 只删除 7 张业务表的行，不删除表或 Flyway 历史。**不要在生产误传 `--reset`**；那是开发重放选项。

## 4. 切换前后

1. 生产切换前确认 `yuni3-mysql`、`yuni3-redis` 在线、应用环境文件为受保护文件，旧 SQLite 已有完整备份。
2. 2026-12-31 的生产切流已执行完成；实际步骤、时点、备份路径和结果归档在工作区 `Notes/MySQL迁移/SQLite迁移MySQL开发记录.md`，操作模板保留在 [deploy/services/CUTOVER.md](../services/CUTOVER.md)。
3. 如果是未来新环境重建：暂停自动部署，停写后重新取最终快照并重跑 Schema/导入/校验；候选版本正常启动后检查消息持续落库、群插件作用域、Steam/MC 表和管理端只读页面。
4. 现行生产若新版本已开始写入，不能仅切回旧镜像/SQLite；回滚边界和 Redis 独立化步骤见运维技能与 Notes 记录。
