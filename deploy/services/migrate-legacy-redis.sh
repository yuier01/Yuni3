#!/usr/bin/env bash
# 把旧内嵌 Redis 的数据目录导入独立 yuni3-redis。
# 默认要求旧 yuni3 容器已经停写；仅开发预填充可用 YUNI_REDIS_ALLOW_LIVE_SNAPSHOT=true
# 通过旧实例 SAVE 后的 RDB 快照导入（不会包含 SAVE 之后的旧实例写入）。
set -Eeuo pipefail

INFRA_DIR="${YUNI_INFRA_DIR:-/srv/docker/yuni-infra}"
REDIS_CONTAINER="${YUNI_REDIS_CONTAINER:-yuni3-redis}"
REDIS_IMAGE="${YUNI_REDIS_IMAGE:-redis:8.8.0-alpine}"
LEGACY_CONTAINER="${YUNI_LEGACY_CONTAINER:-yuni3}"
LEGACY_DIR="${YUNI_LEGACY_REDIS_DIR:-/srv/docker/yuni/redis}"
LEGACY_PORT="${YUNI_LEGACY_REDIS_PORT:-11452}"
ALLOW_LIVE="${YUNI_REDIS_ALLOW_LIVE_SNAPSHOT:-false}"
EXPECTED_KEYS="${YUNI_EXPECTED_REDIS_KEYS:-}"
STAMP="$(date -u +%Y%m%dT%H%M%SZ)"
BOOTSTRAP_CONTAINER=""

die() { printf '[redis-import] ERROR: %s\n' "$*" >&2; exit 1; }
log() { printf '[redis-import] %s\n' "$*"; }
cleanup_bootstrap() {
  if [[ -n "$BOOTSTRAP_CONTAINER" ]]; then
    docker rm -f "$BOOTSTRAP_CONTAINER" >/dev/null 2>&1 || true
  fi
}
trap cleanup_bootstrap EXIT

[[ "$(id -u)" == "0" ]] || die "需要 root 复制和设置 Redis 数据目录权限"
docker inspect "$REDIS_CONTAINER" >/dev/null 2>&1 || die "未找到独立 Redis 容器 $REDIS_CONTAINER"
[[ -s "$LEGACY_DIR/dump.rdb" ]] || die "旧 Redis 缺少 $LEGACY_DIR/dump.rdb"
[[ -d "$LEGACY_DIR/appendonlydir" ]] || die "旧 Redis 缺少 $LEGACY_DIR/appendonlydir"

if [[ "$ALLOW_LIVE" == "true" ]]; then
  log "开发模式：对运行中的旧 Redis 执行 SAVE 并只导入 RDB 快照（不包含此后的写入）"
  docker inspect -f '{{.State.Running}}' "$LEGACY_CONTAINER" 2>/dev/null | grep -qx true \
    || die "开发快照模式要求旧容器 $LEGACY_CONTAINER 正在运行"
  docker exec "$LEGACY_CONTAINER" sh -c \
    'REDISCLI_AUTH="$SPRING_DATA_REDIS_PASSWORD" redis-cli -p "$0" --no-auth-warning SAVE' "$LEGACY_PORT" >/dev/null
else
  if [[ "$(docker inspect -f '{{.State.Running}}' "$LEGACY_CONTAINER" 2>/dev/null || true)" == "true" ]]; then
    die "旧应用容器 $LEGACY_CONTAINER 仍在运行；请先停写并确认其停止，生产不能导入运行态 AOF"
  fi
fi

umask 077
install -d -m 700 "$INFRA_DIR/redis/backup"
LEGACY_BACKUP="$INFRA_DIR/redis/backup/legacy-redis-$STAMP.tar.gz"
tar -C "$LEGACY_DIR" -czf "$LEGACY_BACKUP" dump.rdb appendonlydir
gzip -t "$LEGACY_BACKUP"
chmod 600 "$LEGACY_BACKUP"
log "旧数据备份: $LEGACY_BACKUP"

if [[ "$(docker inspect -f '{{.State.Running}}' "$REDIS_CONTAINER")" == "true" ]]; then
  docker stop "$REDIS_CONTAINER" >/dev/null
fi

DATA_DIR="$INFRA_DIR/redis/data"
PREVIOUS_DIR="$INFRA_DIR/redis/data.pre-import-$STAMP"
if [[ -d "$DATA_DIR" ]]; then mv "$DATA_DIR" "$PREVIOUS_DIR"; fi
install -d -m 700 "$DATA_DIR"
chown -R 999:1000 "$DATA_DIR"

if [[ "$ALLOW_LIVE" == "true" ]]; then
  cp -a "$LEGACY_DIR/dump.rdb" "$DATA_DIR/dump.rdb"
  chown -R 999:1000 "$DATA_DIR"
  # Redis 8 在 appendonly=yes 且存在 AOF manifest 时优先读 AOF；仅复制 RDB 时
  # 需要先用同版本实例从 RDB 生成 AOF，否则会得到一个空的新实例。
  BOOTSTRAP_CONTAINER="${REDIS_CONTAINER}-aof-bootstrap"
  docker rm -f "$BOOTSTRAP_CONTAINER" >/dev/null 2>&1 || true
  docker run -d --name "$BOOTSTRAP_CONTAINER" --user 999:1000 \
    --entrypoint redis-server -v "$DATA_DIR:/data" "$REDIS_IMAGE" \
    --dir /data --appendonly no --save "" >/dev/null
  BOOTSTRAP_READY=false
  for _ in $(seq 1 20); do
    if docker exec "$BOOTSTRAP_CONTAINER" redis-cli ping 2>/dev/null | grep -q PONG; then
      BOOTSTRAP_READY=true
      break
    fi
    sleep 1
  done
  [[ "$BOOTSTRAP_READY" == "true" ]] || die "Redis RDB→AOF 转换实例未能启动"
  docker exec "$BOOTSTRAP_CONTAINER" redis-cli CONFIG SET appendonly yes >/dev/null
  AOF_READY=false
  for _ in $(seq 1 30); do
    if docker exec "$BOOTSTRAP_CONTAINER" redis-cli INFO persistence 2>/dev/null \
      | tr -d '\r' | grep -q '^aof_rewrite_in_progress:0$' \
      && docker exec "$BOOTSTRAP_CONTAINER" test -s /data/appendonlydir/appendonly.aof.manifest; then
      AOF_READY=true
      break
    fi
    sleep 1
  done
  [[ "$AOF_READY" == "true" ]] || die "Redis RDB→AOF 转换未完成"
  docker exec "$BOOTSTRAP_CONTAINER" redis-cli SAVE >/dev/null
  docker stop "$BOOTSTRAP_CONTAINER" >/dev/null
  docker rm -f "$BOOTSTRAP_CONTAINER" >/dev/null 2>&1 || true
  BOOTSTRAP_CONTAINER=""
else
  cp -a "$LEGACY_DIR/dump.rdb" "$DATA_DIR/dump.rdb"
  cp -a "$LEGACY_DIR/appendonlydir" "$DATA_DIR/appendonlydir"
fi
chmod 700 "$DATA_DIR"

docker start "$REDIS_CONTAINER" >/dev/null
READY=false
for _ in $(seq 1 30); do
  if docker exec "$REDIS_CONTAINER" sh -c \
    'REDISCLI_AUTH="$(cat /run/secrets/redis-app)" redis-cli --no-auth-warning --user yuni3_app ping' 2>/dev/null | grep -q PONG; then
    READY=true
    break
  fi
  sleep 1
done
if [[ "$READY" != "true" ]]; then
  docker logs --tail 30 "$REDIS_CONTAINER" >&2 || true
  die "独立 Redis 未能就绪；原数据目录保留在 $PREVIOUS_DIR"
fi

ACTUAL_KEYS="$(docker exec "$REDIS_CONTAINER" sh -c \
  'REDISCLI_AUTH="$(cat /run/secrets/redis-app)" redis-cli --no-auth-warning --user yuni3_app DBSIZE' | tr -d '\r')"
log "导入完成，独立 Redis DBSIZE=$ACTUAL_KEYS；导入前数据目录保留在 $PREVIOUS_DIR"
if [[ -n "$EXPECTED_KEYS" && "$ACTUAL_KEYS" != "$EXPECTED_KEYS" ]]; then
  die "DBSIZE 预期 $EXPECTED_KEYS 但实际 $ACTUAL_KEYS；请保留现场并核对备份"
fi
docker exec "$REDIS_CONTAINER" sh -c \
  'REDISCLI_AUTH="$(cat /run/secrets/redis-app)" redis-cli --no-auth-warning --user yuni3_app INFO persistence' \
  | grep -E '^(aof_enabled|rdb_last_bgsave_status):' | tr -d '\r' || true
