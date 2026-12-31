#!/usr/bin/env bash
# Yuni3 的独立基础设施服务：MySQL 8.4 LTS 与 Redis 8.8.0。
# 仅由运维在 Docker 主机执行；不负责应用镜像的日常发布。
set -Eeuo pipefail

INFRA_DIR="${YUNI_INFRA_DIR:-/srv/docker/yuni-infra}"
MYSQL_CONTAINER="${YUNI_MYSQL_CONTAINER:-yuni3-mysql}"
REDIS_CONTAINER="${YUNI_REDIS_CONTAINER:-yuni3-redis}"
NETWORK="${YUNI_INFRA_NETWORK:-yuni3-net}"
NETWORK_SUBNET="${YUNI_INFRA_SUBNET:-172.30.0.0/24}"
NETWORK_GATEWAY="${YUNI_INFRA_GATEWAY:-172.30.0.1}"
MYSQL_PORT="${YUNI_MYSQL_PORT:-3306}"
REDIS_PORT="${YUNI_REDIS_PORT:-6379}"
MYSQL_IMAGE="${YUNI_MYSQL_IMAGE:-mysql:8.4}"
REDIS_IMAGE="${YUNI_REDIS_IMAGE:-redis:8.8.0-alpine}"
DATABASE="${YUNI_MYSQL_DATABASE:-yuni3}"
LAN_PATTERN="${YUNI_LAN_HOST_PATTERN:-192.168.0.%}"
REDIS_UID=999
REDIS_GID=1000

log() { printf '[infra] %s\n' "$*"; }
die() { printf '[infra] ERROR: %s\n' "$*" >&2; exit 1; }

ensure_secret() {
  local name="$1"
  if [[ ! -s "$INFRA_DIR/secrets/$name.pass" ]]; then
    openssl rand -hex 24 > "$INFRA_DIR/secrets/$name.pass"
  fi
  chmod 600 "$INFRA_DIR/secrets/$name.pass"
}

prepare_files() {
  umask 077
  install -d -m 700 "$INFRA_DIR" "$INFRA_DIR/secrets" \
    "$INFRA_DIR/mysql" "$INFRA_DIR/mysql/data" "$INFRA_DIR/mysql/conf" "$INFRA_DIR/mysql/backup" \
    "$INFRA_DIR/redis" "$INFRA_DIR/redis/data" "$INFRA_DIR/redis/conf" "$INFRA_DIR/redis/backup"
  for name in mysql-root mysql-migrator mysql-app mysql-dev redis-app redis-dev; do
    ensure_secret "$name"
  done

  cat > "$INFRA_DIR/mysql/conf/my.cnf" <<'EOF'
[mysqld]
character-set-server=utf8mb4
collation-server=utf8mb4_0900_ai_ci
default-time-zone=+08:00
max-connections=200
skip-name-resolve
EOF
  chmod 644 "$INFRA_DIR/mysql/conf/my.cnf"

  cat > "$INFRA_DIR/redis/conf/redis.conf" <<'EOF'
bind 0.0.0.0
protected-mode yes
port 6379
dir /data
dbfilename dump.rdb
appendonly yes
appendfilename "appendonly.aof"
appendfsync everysec
save 60 1000
aclfile /usr/local/etc/redis/users.acl
EOF
  chmod 644 "$INFRA_DIR/redis/conf/redis.conf"

  {
    printf 'user default off\n'
    printf 'user yuni3_app on >%s ~* &* +@all\n' "$(cat "$INFRA_DIR/secrets/redis-app.pass")"
    printf 'user yuni3_dev on >%s ~* &* +@read +@connection -@write +info +scan +keys +type +ttl\n' \
      "$(cat "$INFRA_DIR/secrets/redis-dev.pass")"
  } > "$INFRA_DIR/redis/conf/users.acl"

  # Redis 镜像内进程为 uid=999、gid=1000；只让该进程读取配置和访问数据目录。
  chown -R "$REDIS_UID:$REDIS_GID" "$INFRA_DIR/redis/conf" "$INFRA_DIR/redis/data"
  chmod 750 "$INFRA_DIR/redis/conf"
  chmod 640 "$INFRA_DIR/redis/conf/redis.conf" "$INFRA_DIR/redis/conf/users.acl"
  chmod 700 "$INFRA_DIR/redis/data"
}

ensure_network() {
  if ! docker network inspect "$NETWORK" >/dev/null 2>&1; then
    log "创建专用网络 $NETWORK"
    docker network create --driver bridge --subnet "$NETWORK_SUBNET" --gateway "$NETWORK_GATEWAY" "$NETWORK" >/dev/null
  fi
}

container_exists() { docker container inspect "$1" >/dev/null 2>&1; }
container_running() { [[ "$(docker inspect -f '{{.State.Running}}' "$1" 2>/dev/null || true)" == "true" ]]; }

start_mysql() {
  if container_exists "$MYSQL_CONTAINER"; then
    if ! container_running "$MYSQL_CONTAINER"; then docker start "$MYSQL_CONTAINER" >/dev/null; fi
    return
  fi
  log "创建 $MYSQL_CONTAINER（发布 0.0.0.0:$MYSQL_PORT -> 3306）"
  docker run -d --name "$MYSQL_CONTAINER" --restart unless-stopped \
    --network "$NETWORK" --hostname "$MYSQL_CONTAINER" \
    -p "0.0.0.0:$MYSQL_PORT:3306" \
    -e MYSQL_ROOT_PASSWORD_FILE=/run/secrets/mysql-root \
    -e "MYSQL_DATABASE=$DATABASE" \
    -e TZ=Asia/Shanghai \
    -v "$INFRA_DIR/mysql/data:/var/lib/mysql" \
    -v "$INFRA_DIR/mysql/conf/my.cnf:/etc/mysql/conf.d/yuni.cnf:ro" \
    -v "$INFRA_DIR/secrets/mysql-root.pass:/run/secrets/mysql-root:ro" \
    "$MYSQL_IMAGE" >/dev/null
}

start_redis() {
  if container_exists "$REDIS_CONTAINER"; then
    if ! container_running "$REDIS_CONTAINER"; then docker start "$REDIS_CONTAINER" >/dev/null; fi
    return
  fi
  log "创建 $REDIS_CONTAINER（发布 0.0.0.0:$REDIS_PORT -> 6379）"
  docker run -d --name "$REDIS_CONTAINER" --restart unless-stopped \
    --network "$NETWORK" --hostname "$REDIS_CONTAINER" \
    -p "0.0.0.0:$REDIS_PORT:6379" \
    -e TZ=Asia/Shanghai \
    -v "$INFRA_DIR/redis/data:/data" \
    -v "$INFRA_DIR/redis/conf:/usr/local/etc/redis:ro" \
    -v "$INFRA_DIR/secrets/redis-app.pass:/run/secrets/redis-app:ro" \
    --health-cmd 'redis-cli --no-auth-warning --user yuni3_app --pass "$(cat /run/secrets/redis-app)" ping | grep -q PONG' \
    --health-interval 10s --health-timeout 5s --health-retries 5 \
    "$REDIS_IMAGE" redis-server /usr/local/etc/redis/redis.conf >/dev/null
}

wait_mysql() {
  local i
  for i in $(seq 1 60); do
    if docker exec "$MYSQL_CONTAINER" sh -c \
      'MYSQL_PWD="$(cat /run/secrets/mysql-root)" mysqladmin ping -uroot --silent' >/dev/null 2>&1; then
      return 0
    fi
    sleep 2
  done
  die "$MYSQL_CONTAINER 在 120 秒内未就绪"
}

wait_redis() {
  local i
  for i in $(seq 1 30); do
    if docker exec "$REDIS_CONTAINER" sh -c \
      'REDISCLI_AUTH="$(cat /run/secrets/redis-app)" redis-cli --no-auth-warning --user yuni3_app ping' 2>/dev/null | grep -q PONG; then
      return 0
    fi
    sleep 1
  done
  die "$REDIS_CONTAINER 在 30 秒内未就绪"
}

provision_accounts() {
  # 密码只经 stdin 交给 mysql 客户端，不出现在命令行参数或日志中。
  # 应用账号只有 DML；迁移账号在应用网段/LAN 可执行 DDL；开发账号只读。
  local sql
  sql="$(
    printf "CREATE USER IF NOT EXISTS 'yuni3_app'@'172.30.%%' IDENTIFIED BY '%s';" "$(cat "$INFRA_DIR/secrets/mysql-app.pass")"
    printf "ALTER USER 'yuni3_app'@'172.30.%%' IDENTIFIED BY '%s';" "$(cat "$INFRA_DIR/secrets/mysql-app.pass")"
    printf "CREATE USER IF NOT EXISTS 'yuni3_app'@'%s' IDENTIFIED BY '%s';" "$LAN_PATTERN" "$(cat "$INFRA_DIR/secrets/mysql-app.pass")"
    printf "ALTER USER 'yuni3_app'@'%s' IDENTIFIED BY '%s';" "$LAN_PATTERN" "$(cat "$INFRA_DIR/secrets/mysql-app.pass")"
    printf "CREATE USER IF NOT EXISTS 'yuni3_migrator'@'172.30.%%' IDENTIFIED BY '%s';" "$(cat "$INFRA_DIR/secrets/mysql-migrator.pass")"
    printf "ALTER USER 'yuni3_migrator'@'172.30.%%' IDENTIFIED BY '%s';" "$(cat "$INFRA_DIR/secrets/mysql-migrator.pass")"
    printf "CREATE USER IF NOT EXISTS 'yuni3_migrator'@'%s' IDENTIFIED BY '%s';" "$LAN_PATTERN" "$(cat "$INFRA_DIR/secrets/mysql-migrator.pass")"
    printf "ALTER USER 'yuni3_migrator'@'%s' IDENTIFIED BY '%s';" "$LAN_PATTERN" "$(cat "$INFRA_DIR/secrets/mysql-migrator.pass")"
    printf "CREATE USER IF NOT EXISTS 'yuni3_dev'@'%s' IDENTIFIED BY '%s';" "$LAN_PATTERN" "$(cat "$INFRA_DIR/secrets/mysql-dev.pass")"
    printf "ALTER USER 'yuni3_dev'@'%s' IDENTIFIED BY '%s';" "$LAN_PATTERN" "$(cat "$INFRA_DIR/secrets/mysql-dev.pass")"
    printf "GRANT SELECT, INSERT, UPDATE, DELETE ON \`%s\`.* TO 'yuni3_app'@'172.30.%%';" "$DATABASE"
    printf "GRANT SELECT, INSERT, UPDATE, DELETE ON \`%s\`.* TO 'yuni3_app'@'%s';" "$DATABASE" "$LAN_PATTERN"
    printf "GRANT ALL PRIVILEGES ON \`%s\`.* TO 'yuni3_migrator'@'172.30.%%';" "$DATABASE"
    printf "GRANT ALL PRIVILEGES ON \`%s\`.* TO 'yuni3_migrator'@'%s';" "$DATABASE" "$LAN_PATTERN"
    printf "GRANT SELECT ON \`%s\`.* TO 'yuni3_dev'@'%s';" "$DATABASE" "$LAN_PATTERN"
    printf "FLUSH PRIVILEGES;"
  )"
  docker exec -i -e "MYSQL_PWD=$(cat "$INFRA_DIR/secrets/mysql-root.pass")" \
    "$MYSQL_CONTAINER" mysql -uroot --default-character-set=utf8mb4 <<< "$sql"
  unset sql
}

backup_mysql() {
  local stamp out tmp
  stamp="$(date -u +%Y%m%dT%H%M%SZ)"
  out="$INFRA_DIR/mysql/backup/$DATABASE-$stamp.sql.gz"
  tmp="$out.partial"
  umask 077
  docker exec -e "MYSQL_PWD=$(cat "$INFRA_DIR/secrets/mysql-root.pass")" "$MYSQL_CONTAINER" \
    mysqldump -uroot --default-character-set=utf8mb4 --single-transaction --routines --triggers --hex-blob --databases "$DATABASE" \
    | gzip -c > "$tmp"
  gzip -t "$tmp"
  mv "$tmp" "$out"
  chmod 600 "$out"
  log "MySQL 备份完成: $out"
}

backup_redis() {
  local stamp out tmp
  stamp="$(date -u +%Y%m%dT%H%M%SZ)"
  out="$INFRA_DIR/redis/backup/redis-$stamp.tar.gz"
  tmp="$out.partial"
  umask 077
  docker exec "$REDIS_CONTAINER" sh -c \
    'REDISCLI_AUTH="$(cat /run/secrets/redis-app)" redis-cli --no-auth-warning --user yuni3_app SAVE' >/dev/null
  tar -C "$INFRA_DIR/redis/data" -czf "$tmp" dump.rdb appendonlydir
  gzip -t "$tmp"
  mv "$tmp" "$out"
  chmod 600 "$out"
  log "Redis 备份完成: $out"
}

show_status() {
  docker ps --filter "name=^/$MYSQL_CONTAINER$" --filter "name=^/$REDIS_CONTAINER$" \
    --format '{{.Names}}|{{.Status}}|{{.Ports}}'
}

require_root() {
  if [[ "$(id -u)" != "0" ]]; then
    die "需要 root 读取受保护配置并设置 Redis 目录权限"
  fi
  command -v docker >/dev/null || die "缺少 docker"
  command -v openssl >/dev/null || die "缺少 openssl"
}

usage() {
  cat <<'EOF'
用法: infra.sh <up|status|stop|backup-mysql|backup-redis>
  up            准备目录/密钥/配置，创建网络并启动现有版本的服务，创建分级 MySQL 账号
  status        显示 MySQL、Redis 容器及端口映射
  stop          停止两个基础设施容器（不删除容器或数据卷）
  backup-mysql  一致性逻辑备份到 mysql/backup，root-only
  backup-redis  SAVE 后打包 RDB/AOF 到 redis/backup，root-only
环境变量: YUNI_INFRA_DIR, YUNI_MYSQL_PORT, YUNI_REDIS_PORT, YUNI_INFRA_SUBNET, YUNI_LAN_HOST_PATTERN
EOF
}

main() {
  local cmd="${1:-}"
  case "$cmd" in
    up)
      require_root
      prepare_files
      ensure_network
      start_mysql
      wait_mysql
      provision_accounts
      start_redis
      wait_redis
      log "基础设施就绪；MySQL 与 Redis 端口均发布到 0.0.0.0"
      show_status
      ;;
    status)
      show_status
      ;;
    stop)
      require_root
      container_exists "$MYSQL_CONTAINER" && docker stop "$MYSQL_CONTAINER" >/dev/null
      container_exists "$REDIS_CONTAINER" && docker stop "$REDIS_CONTAINER" >/dev/null
      log "基础设施已停止（容器与数据保留）"
      ;;
    backup-mysql)
      require_root
      backup_mysql
      ;;
    backup-redis)
      require_root
      backup_redis
      ;;
    *)
      usage
      exit 2
      ;;
  esac
}

main "$@"
