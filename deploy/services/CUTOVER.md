# 生产切换操作清单（2026-12-31 已执行）

> 适用范围：把仍使用 SQLite + 内嵌 Redis 的 `yuni3` 切到 MySQL + 独立 Redis。
> **执行状态：2026-12-31 23:39（北京时间）已按本清单完成切流，生效提交 `c709bac`，GitHub Actions run `52991635702`，`state.json` 的 `host_image` 为 `ghcr.io/yuier01/yuni3@sha256:174211582c77435d24f0d7dbb6911c4b631df1e1273fc1814b41eea7624655fe`。** 切后已观察到 MySQL 新消息写入、Redis 3 个 key、Bot 在线、OneBot 适配器 `ACTIVE`、23 个插件全部加载成功。
>
> 本文保留为切流复盘和新部署机重建参考。**现行生产已经开始写 MySQL/独立 Redis，严禁再次按本文对生产执行导入或 `--reset`。** 新应用一旦写入，不能再只靠 `release.sh` 自动回滚恢复数据。

## 0. 前置条件

- 分支已评审、合并并构建出可在生产使用的宿主镜像；记录镜像 digest，不要用开发临时 tag。
- `/srv/docker/yuni-infra/infra.sh`、`migrate-legacy-redis.sh` 以及 `mysql/backup`、`redis/backup` 目录已就绪且仅 root 可读写。
- `/srv/docker/yuni/config/mysql.env`、`redis.env` 为 root-only，值来自 `/srv/docker/yuni-infra/secrets/*.pass`；`application-prod.yml` 已按新配置键调整并保留原有 Bot/OneBot 配置。
- 已演练停止窗口、回滚边界和以下恢复步骤；已暂停自动发布或准备在窗口内阻断自动发布。
- 已备份 `/srv/docker/yuni/config`、`deploy`、旧 SQLite、旧 Redis 目录和旧镜像 ID；通知维护窗口及可能的消息缺口。

## 1. 切前确认

```bash
bash /srv/docker/yuni-infra/infra.sh status
bash /srv/docker/yuni-infra/infra.sh backup-mysql

# 只记录旧内嵌 Redis key 数量，不打印密码或 key 内容
docker exec yuni3 sh -c \
  'REDISCLI_AUTH="$SPRING_DATA_REDIS_PASSWORD" redis-cli -p 11452 --no-auth-warning DBSIZE'

docker inspect yuni3 --format '{{.Image}} {{.State.Running}}'
```

确认 MySQL、Redis 的 `0.0.0.0:3306`、`0.0.0.0:6379` 对项目 LAN 可达，并用受保护凭据实际连接一次。

## 2. 停写、最终快照与 Redis 导入

1. 停止旧 `yuni3`，确认 `State.Running=false`。此后的 QQ 实时消息可能不补录，属于维护窗口内接受的缺口。
2. 用 SQLite `.backup` 对已停写的 `/srv/docker/yuni/data/yuni3.db` 生成最终快照并记录 SHA-256；同时备份旧 Redis 目录 `/srv/docker/yuni/redis`。
3. 从最终快照重新执行 Schema 迁移（应已是 V1）和导入；不要复用之前的开发快照：

```bash
python3 /path/to/migrate_sqlite_to_mysql.py \
  --sqlite /path/to/final-yuni3.db \
  --mysql-host 192.168.0.103 --mysql-user yuni3_migrator \
  --mysql-password-file /path/to/root-only/mysql-migrator.pass \
  --mysql-database yuni3 --apply --reset --expect-source-sha256 <final-sha256>
```

`--reset` 只允许在确认目标为 Yuni3 业务库且旧应用已停写后使用；它会删除目标 7 张业务表的现有行。看到全字段校验通过、自增水位正确后再继续。

4. 使用**默认停写模式**导入旧内嵌 Redis（不要传 `YUNI_REDIS_ALLOW_LIVE_SNAPSHOT`）：

```bash
YUNI_EXPECTED_REDIS_KEYS=<停写前记录的 key 数> \
  bash /srv/docker/yuni-infra/migrate-legacy-redis.sh
```

脚本拒绝在旧 `yuni3` 仍运行时执行，并把旧数据目录和导入前的新数据目录保存在 `/srv/docker/yuni-infra/redis/`。

## 3. 配置与部署

1. 把新版本 `release.sh` 部署到宿主机实际使用的 `/srv/docker/yuni/release.sh`；确认 `config/mysql.env`、`config/redis.env` 可读且 `application-prod.yml` 的 `spring.datasource.*`、`spring.flyway.*`、`spring.data.redis.*` 指向新栈。
2. 首次切换时把 `YUNI_ROLLBACK_ENABLED=false` 写入 `config/release.env`（2026-12-31 已执行并在观察期保留），防止健康检查失败时自动回到旧 SQLite/内嵌 Redis。
3. 用新的不可变镜像 digest 启动 `yuni3`；`release.sh` 会加入 `yuni3-net`，先备份 MySQL，再重建应用容器。不要把 MySQL、Redis 容器一起重建。
4. 查看 `docker ps`：`yuni3` 仍存在，`yuni3-mysql`、`yuni3-redis` 保持运行且端口仍为 `0.0.0.0`。

## 4. 切换后验收

- 管理页面可登录；`/admin/database/tables` 返回 7 张白名单表、`receive_message` total 等于最终快照行数。
- `/admin/redis/keys`（或等价只读接口）可访问，独立 Redis `DBSIZE` 与停写前记录一致；`INFO persistence` 中 `aof_enabled=1`、`rdb_last_bgsave_status=ok`。
- 发送一条测试消息后，MySQL `receive_message` 连续新增、自增 ID 接续、插件/Steam/MC 功能正常；`docker logs yuni3` 无数据库/Redis 认证错误。
- 重新执行 `infra.sh backup-mysql`、`backup-redis` 并保留成功文件；观察 1–2 周后再归档旧 SQLite/旧 Redis。

## 5. 失败与回滚

- 只在**新应用尚未写入 MySQL/独立 Redis 之前**，可以停止新容器并恢复旧镜像、旧 SQLite、旧内嵌 Redis；恢复前先复制当前失败现场。
- 一旦新应用已接收消息或插件写入，旧 SQLite 不是最新数据。此时优先修前向，或从维护窗口的 MySQL 备份恢复并接受窗口后的数据差异；不能把“镜像自动回滚成功”当成数据回滚成功。
- 旧内嵌 Redis 与独立 Redis 不得同时写同一数据目录；不要为回滚而启动旧容器并让它继续运行。
- 独立 Redis 或 MySQL 本身故障时，先确认容器日志、认证和磁盘，再决定是否前向恢复；不要用 `docker compose down -v`、`docker volume rm` 或删除 `/srv/docker/yuni-infra` 作为排障手段。
