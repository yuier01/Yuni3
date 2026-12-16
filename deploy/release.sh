#!/usr/bin/env bash
# Executed only by yuni-deploy-agent on the private deployment host.
set -Eeuo pipefail

readonly HOST_IMAGE="${1:-}"
readonly ADAPTER_IMAGE="${2:-}"
readonly DEPLOY_DIR="/srv/docker/yuni"
readonly CONTAINER="yuni3"
readonly LOG_DIR="$DEPLOY_DIR/deploy"
readonly LOCK_FILE="$LOG_DIR/release.lock"
readonly ADAPTER_FILE="$DEPLOY_DIR/adapter/onebot.jar"
readonly ADAPTER_BACKUP="$DEPLOY_DIR/deploy/onebot.jar.previous"
readonly OLD_IMAGE_FILE="$DEPLOY_DIR/deploy/previous-image-id"
readonly STAMP="$(date -u +%Y%m%dT%H%M%SZ)"

[[ "$HOST_IMAGE" =~ ^ghcr\.io/yuier01/yuni3@sha256:[0-9a-f]{64}$ ]] || { echo "invalid host image"; exit 64; }
[[ "$ADAPTER_IMAGE" =~ ^ghcr\.io/yuier01/yuni3-adapter-onebot@sha256:[0-9a-f]{64}$ ]] || { echo "invalid adapter image"; exit 64; }
mkdir -p "$LOG_DIR" "$DEPLOY_DIR/adapter" "$DEPLOY_DIR/backup"
chmod 700 "$LOG_DIR"
exec 9>"$LOCK_FILE"
flock -n 9 || { echo "another deployment is running"; exit 75; }
exec > >(tee -a "$LOG_DIR/release.log") 2>&1

cleanup() {
  if [[ -n "${host_cid:-}" ]]; then docker rm -f "$host_cid" >/dev/null 2>&1 || true; fi
}
trap cleanup EXIT

start_container() {
  local image="$1"
  local env_args=()
  if [[ -f "$DEPLOY_DIR/config/admin.env" ]]; then env_args=(--env-file "$DEPLOY_DIR/config/admin.env"); fi
  docker run -d --name "$CONTAINER" --restart always \
    --network yuni3-net -e SPRING_DATA_REDIS_HOST=yuni3-redis \
    --env-file "$DEPLOY_DIR/config/redis.env" \
    -p 11451:80 -p 11533:3005 \
    -e JAVA_OPTS="-Dhttps.proxyHost=192.168.0.102 -Dhttps.proxyPort=7897 -Dhttp.proxyHost=192.168.0.102 -Dhttp.proxyPort=7897 -DnonProxyHosts=localhost|127.0.0.1|192.168.*|10.*|172.*|175.27.222.170" \
    -e HTTP_PROXY=http://192.168.0.102:7897 -e HTTPS_PROXY=http://192.168.0.102:7897 \
    -e NO_PROXY=localhost,127.0.0.1,192.168.0.0/16,10.0.0.0/8,172.16.0.0/12,175.27.222.170 \
    "${env_args[@]}" \
    -v "$DEPLOY_DIR/config:/app/config:ro" \
    -v "$DEPLOY_DIR/data:/app/data" \
    -v "$DEPLOY_DIR/logs:/app/logs" \
    -v "$DEPLOY_DIR/plugins:/app/plugins" \
    -v "$DEPLOY_DIR/adapter:/app/adapter" \
    -v /etc/localtime:/etc/localtime:ro -v /etc/timezone:/etc/timezone:ro \
    "$image" >/dev/null
}

wait_ready() {
  for _ in $(seq 1 90); do
    if [[ "$(docker inspect -f '{{.State.Running}}' "$CONTAINER" 2>/dev/null || true)" != "true" ]]; then sleep 2; continue; fi
    if docker logs "$CONTAINER" 2>&1 | grep -q 'Yuni 启动完毕' \
        && curl -fsS --max-time 3 -o /dev/null http://127.0.0.1:11451/; then
      return 0
    fi
    sleep 2
  done
  return 1
}

echo "[release] start $STAMP host=$HOST_IMAGE adapter=$ADAPTER_IMAGE"
docker pull "$HOST_IMAGE"
# Redis 是独立持久化服务，不随宿主容器重建。
docker network inspect yuni3-net >/dev/null 2>&1 || docker network create yuni3-net >/dev/null
if ! docker ps --format '{{.Names}}' | grep -qx yuni3-redis; then
  docker image inspect redis:8-alpine >/dev/null 2>&1 || docker pull redis:8-alpine >/dev/null
  docker rm -f yuni3-redis >/dev/null 2>&1 || true
  docker run -d --name yuni3-redis --restart always --network yuni3-net --network-alias yuni3-redis \
    -v "$DEPLOY_DIR/redis:/data" \
    -v "$DEPLOY_DIR/config/redis.conf:/usr/local/etc/redis/redis.conf:ro" \
    redis:8-alpine redis-server /usr/local/etc/redis/redis.conf >/dev/null
  echo "[release] started persistent Redis container yuni3-redis"
fi
# 仅首次部署用宿主镜像内随版本构建的 OneBot jar 做种子；之后保留已独立安装的
# 适配器制品，避免每次宿主升级重复写入同版本不同摘要的 jar。
if [[ ! -s "$ADAPTER_FILE" ]]; then
  host_cid="$(docker create "$HOST_IMAGE")"
  docker cp "$host_cid:/app/bundled-adapters/onebot.jar" "$ADAPTER_FILE.new"
  docker rm -f "$host_cid" >/dev/null 2>&1 || true
  unset host_cid
  chmod 644 "$ADAPTER_FILE.new"
else
  rm -f "$ADAPTER_FILE.new"
fi

old_image_id="$(docker inspect -f '{{.Image}}' "$CONTAINER" 2>/dev/null || true)"
echo "$old_image_id" > "$OLD_IMAGE_FILE"
if [[ -f "$ADAPTER_FILE" ]]; then cp -f "$ADAPTER_FILE" "$ADAPTER_BACKUP"; else rm -f "$ADAPTER_BACKUP"; fi
if [[ -f "$DEPLOY_DIR/data/yuni3.db" ]] && command -v sqlite3 >/dev/null; then
  sqlite3 "$DEPLOY_DIR/data/yuni3.db" ".backup '$DEPLOY_DIR/backup/yuni3-$STAMP.db'"
else
  cp -f "$DEPLOY_DIR/data/yuni3.db" "$DEPLOY_DIR/backup/yuni3-$STAMP.db" 2>/dev/null || true
fi
if [[ -f "$ADAPTER_FILE.new" ]]; then mv -f "$ADAPTER_FILE.new" "$ADAPTER_FILE"; fi

if docker ps -a --format '{{.Names}}' | grep -qx "$CONTAINER"; then
  docker stop "$CONTAINER" >/dev/null
  docker rm "$CONTAINER" >/dev/null
fi

if start_container "$HOST_IMAGE" && wait_ready; then
  echo "[release] success $STAMP"
  exit 0
fi

echo "[release] new version unhealthy; rolling back"
docker logs --tail 80 "$CONTAINER" 2>&1 || true
docker rm -f "$CONTAINER" >/dev/null 2>&1 || true
if [[ -f "$ADAPTER_BACKUP" ]]; then cp -f "$ADAPTER_BACKUP" "$ADAPTER_FILE"; fi
if [[ -n "$old_image_id" ]]; then
  if start_container "$old_image_id" && wait_ready; then
    echo "[release] rollback succeeded"
  else
    echo "[release] rollback failed" >&2
  fi
fi
exit 1
