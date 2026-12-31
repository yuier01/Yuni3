# MySQL / Redis 独立基础设施

`infra.sh` 只管理系统数据服务，与 `yuni3` 应用镜像的日常发布解耦。容器名和默认位置：

| 服务 | 容器 | 默认发布 | 数据目录 |
|---|---|---|---|
| MySQL 8.4 LTS | `yuni3-mysql` | `0.0.0.0:3306 -> 3306` | `/srv/docker/yuni-infra/mysql/data` |
| Redis 8.8.0 | `yuni3-redis` | `0.0.0.0:6379 -> 6379` | `/srv/docker/yuni-infra/redis/data` |

MySQL 与 Redis 都接入 `yuni3-net`，容器内使用 `yuni3-mysql:3306`、`yuni3-redis:6379`。应用容器不再内置 Redis，也不再挂载 Redis 数据目录。

## 首次部署

在 Docker 主机以 root 执行：

```bash
install -d -m 700 /srv/docker/yuni-infra
install -m 700 deploy/services/infra.sh /srv/docker/yuni-infra/infra.sh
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
- 备份目前只证明可生成、可解压；生产使用前必须配置异机副本、保留期，并在隔离环境实际恢复。恢复属于维护操作，不要直接覆盖正在使用的数据目录。
- `release.sh` 在发布前调用 `backup-mysql`；首次从内嵌 Redis 切到独立 Redis 时，先单独备份旧 `/srv/docker/yuni/redis` 目录，再停止旧容器，复制数据到新目录并启动独立 Redis。旧的 `/srv/docker/yuni/redis` 不得与独立 Redis 同时挂载写入。

## 与应用发布的关系

`release.sh` 和 `deploy.sh` 只停止/重建 `yuni3` 应用容器；不再停止或删除 `yuni3-redis`。基础设施升级应单独备份、停止、更新镜像并验证；不要把它混入日常 Bot 发布。

首次数据切换建议设置 `YUNI_ROLLBACK_ENABLED=false`，避免新版本未通过时自动回到仍使用 SQLite/内嵌 Redis 的旧状态；确认新栈写入后的普通发布再启用镜像自动回滚。应用镜像回滚不恢复 MySQL/Redis 数据。

`yuni3_test` 仅用于集成测试，不属于 `infra.sh up` 创建的正式数据库，也不能对它运行自动回滚或生产备份恢复。
