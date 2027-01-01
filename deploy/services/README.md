# MySQL / Redis 独立基础设施

`infra.sh` 只管理系统数据服务，与 `yuni3` 应用镜像的日常发布解耦。容器名和默认位置：

| 服务 | 容器 | 默认发布 | 数据目录 |
|---|---|---|---|
| MySQL 8.4 LTS | `yuni3-mysql` | `0.0.0.0:3306 -> 3306` | `/srv/docker/yuni-infra/mysql/data` |
| Redis 8.8.0 | `yuni3-redis` | `0.0.0.0:6379 -> 6379` | `/srv/docker/yuni-infra/redis/data` |

MySQL 与 Redis 都接入 `yuni3-net`，容器内使用 `yuni3-mysql:3306`、`yuni3-redis:6379`。应用容器不再内置 Redis，也不再挂载 Redis 数据目录。

生产已在 **2026-12-31** 按维护窗口完成 SQLite + 内嵌 Redis → MySQL + 独立 Redis 的切流；当时的操作记录见工作区 `Notes/MySQL迁移/SQLite迁移MySQL开发记录.md`。本文后续的“首次部署/首次切换”章节保留为部署新环境或灾备重建的说明，不要对现行生产重复执行导入或 `--reset`。完整历史操作步骤见 [CUTOVER.md](CUTOVER.md)。

## 首次部署

在 Docker 主机以 root 执行：

```bash
install -d -m 700 /srv/docker/yuni-infra
install -m 700 deploy/services/infra.sh /srv/docker/yuni-infra/infra.sh
install -m 700 deploy/services/migrate-legacy-redis.sh /srv/docker/yuni-infra/migrate-legacy-redis.sh
bash /srv/docker/yuni-infra/infra.sh up
```

`up` 是幂等的：准备目录、随机密钥（只生成一次）、MySQL/Redis 配置、专用网络并启动/确认服务，然后创建数据库账号。密钥位于 `/srv/docker/yuni-infra/secrets/*.pass`（root-only）；不要在命令行、聊天或文档中粘贴。

把应用环境文件复制到应用配置目录并改为真实值：

```bash
install -m 600 deploy/config-examples/mysql.env.example /srv/docker/yuni/config/mysql.env
install -m 600 deploy/config-examples/redis.env.example /srv/docker/yuni/config/redis.env
```

`mysql.env` 的应用账号密码对应 `mysql-app.pass`，迁移账号密码对应 `mysql-migrator.pass`；`redis.env` 的密码对应 `redis-app.pass`。`release.sh` 会加入 `yuni3-net` 并显式传递这些文件。

## 端口与访问边界

- MySQL 和 Redis 的发布地址均为 `0.0.0.0`，开发机和同一受信网络内主机可以直接连接；不要求 SSH 隧道。
- 默认端口可用 `YUNI_MYSQL_PORT`、`YUNI_REDIS_PORT` 覆盖；容器内仍用 3306/6379。不要把这两个端口再映射到公网 relay，也不要删减为只绑定 `127.0.0.1`。
- 本机对 Docker 发布端口绕过 UFW 的问题保持警惕；若主机存在公网接口，必须用 `DOCKER-USER`/nftables/上游防火墙仅为受信局域网或 VPN 放行，并用允许、拒绝两种来源实测。
- MySQL 账号：
  - `yuni3_app`：对业务库只有 `SELECT/INSERT/UPDATE/DELETE`，应用运行与 Flyway 使用不同账号；
  - `yuni3_migrator`：仅用于 Flyway/迁移，在应用网络与局域网可使用 DDL；
  - `yuni3_dev`：局域网只读账号，用于开发机排查。
- Redis ACL：`default` 关闭；`yuni3_app` 为应用读写的完整命令权限，`yuni3_dev` 为只读/连接/信息类命令（写命令被拒绝）。不要启用无密码访问。

## 日常操作

```bash
bash /srv/docker/yuni-infra/infra.sh status
bash /srv/docker/yuni-infra/infra.sh backup-mysql
bash /srv/docker/yuni-infra/infra.sh backup-redis
bash /srv/docker/yuni-infra/infra.sh stop
```

- MySQL 备份：`mysqldump --single-transaction --routines --triggers --hex-blob --databases yuni3`，gzip 压缩后为 root-only 文件，位于 `mysql/backup/`。
- Redis 备份：先 `SAVE` 再打包 `dump.rdb` 和 `appendonlydir/`，位于 `redis/backup/`。
- 已在开发与切流后实际生成 MySQL/Redis 备份并在隔离实例做恢复演练；生产仍必须补齐异机副本和保留期。恢复属于维护操作，不要直接覆盖正在使用的数据目录。
- `release.sh` 在发布前调用 `backup-mysql`，不会备份 SQLite 或重建基础设施容器。旧 `/srv/docker/yuni/redis` 和旧 `data/yuni3.db` 只作为切流前现场保留在宿主机；不要把它们挂给新服务或再用旧镜像写入。

### 迁移旧内嵌 Redis 数据

`migrate-legacy-redis.sh` 把旧 `/srv/docker/yuni/redis` 数据导入独立 `yuni3-redis` 的数据目录，并备份旧目录和导入前的数据目录。它需要 root，只使用受保护数据，不输出 key 内容。

**生产/停写模式（默认）**：先暂停自动发布并停止 `yuni3`，确认其已停写，再执行：

```bash
bash /srv/docker/yuni-infra/migrate-legacy-redis.sh
```

此模式复制旧 `dump.rdb` 和完整 `appendonlydir/`，随后启动独立 Redis（读取完整 AOF）。脚本会拒绝在旧容器仍运行时执行；执行后不要立刻启动旧镜像或旧 Redis，否则会形成分叉写入。

**仅开发预填充**（项目开发阶段实际使用的模式）：旧 Bot 仍在运行时不停止它，由旧实例执行 `SAVE` 后只导入 RDB 快照。导入后先以同版本临时实例把 RDB 转成 AOF，再启动独立 Redis：

```bash
YUNI_REDIS_ALLOW_LIVE_SNAPSHOT=true YUNI_EXPECTED_REDIS_KEYS=3 \
  bash /srv/docker/yuni-infra/migrate-legacy-redis.sh
```

实时快照只代表 `SAVE` 时刻，不包含此后的旧实例写入，**不能用于生产最终切换**。导入结束后用带应用凭据的 `DBSIZE` 与旧实例快照比较；如果设置 `YUNI_EXPECTED_REDIS_KEYS`，不匹配会以非零退出。旧数据备份、导入前的新数据目录和失败的现场均予保留，不用 `rm` 自动清理。

## 与应用发布的关系

`release.sh` 和 `deploy.sh` 只停止/重建 `yuni3` 应用容器；不再停止或删除 `yuni3-redis`。基础设施升级应单独备份、停止、更新镜像并验证；不要把它混入日常 Bot 发布。

首次数据切换已在 2026-12-31 完成，当前 `/srv/docker/yuni/config/release.env` 保留 `YUNI_ROLLBACK_ENABLED=false`，避免自动退回旧 SQLite/内嵌 Redis 状态；观察 1–2 周稳定后再由项目拥有者决定是否恢复默认自动镜像回滚。即使恢复镜像回滚，也不会恢复 MySQL/Redis 数据。之后的 `2027-01-01` 适配器 **0.1.2** 升级仍是独立制品操作，不改变上述数据架构。

`yuni3_test` 仅用于集成测试，不属于 `infra.sh up` 创建的正式数据库，也不能对它运行自动回滚或生产备份恢复。
