#!/usr/bin/env bash
# Executed only by yuni-deploy-agent on the private deployment host.
set -Eeuo pipefail

readonly HOST_IMAGE="${1:-}"
readonly ADAPTER_IMAGE="${2:-}"
DEPLOY_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
if [[ -f "$DEPLOY_DIR/config/release.env" ]]; then
  set -a
  # shellcheck disable=SC1091
  source "$DEPLOY_DIR/config/release.env"
  set +a
fi
readonly DEPLOY_DIR
readonly CONTAINER="${YUNI_CONTAINER:-yuni3}"
readonly HTTP_PORT="${YUNI_HTTP_PORT:-11451}"
readonly PLUGIN_PORT="${YUNI_PLUGIN_PORT:-}"
readonly NETWORK="${YUNI_INFRA_NETWORK:-yuni3-net}"
readonly INFRA_SCRIPT="${YUNI_INFRA_SCRIPT:-/srv/docker/yuni-infra/infra.sh}"
readonly REDIS_HOST_VALUE="${YUNI_REDIS_HOST:-yuni3-redis}"
readonly REDIS_USERNAME_VALUE="${YUNI_REDIS_USERNAME:-yuni3_app}"
readonly ROLLBACK_ENABLED="${YUNI_ROLLBACK_ENABLED:-true}"
readonly MYSQL_DEPENDENCY="${YUNI_MYSQL_CONTAINER:-yuni3-mysql}"
readonly REDIS_DEPENDENCY="${YUNI_REDIS_CONTAINER:-yuni3-redis}"
readonly JAVA_OPTS_VALUE="${YUNI_JAVA_OPTS:-}"
readonly HTTP_PROXY_VALUE="${YUNI_HTTP_PROXY:-}"
readonly HTTPS_PROXY_VALUE="${YUNI_HTTPS_PROXY:-}"
readonly NO_PROXY_VALUE="${YUNI_NO_PROXY:-localhost,127.0.0.1}"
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
  local port_args=(-p "$HTTP_PORT:80")
  if [[ -n "$PLUGIN_PORT" ]]; then port_args+=(-p "$PLUGIN_PORT:3005"); fi
  if [[ -f "$DEPLOY_DIR/config/admin.env" ]]; then env_args+=(--env-file "$DEPLOY_DIR/config/admin.env"); fi
  if [[ -f "$DEPLOY_DIR/config/redis.env" ]]; then env_args+=(--env-file "$DEPLOY_DIR/config/redis.env"); fi
  env_args+=(--env-file "$DEPLOY_DIR/config/mysql.env")
  local runtime_args=()
  if [[ -n "$JAVA_OPTS_VALUE" ]]; then runtime_args+=(-e "JAVA_OPTS=$JAVA_OPTS_VALUE"); fi
  if [[ -n "$HTTP_PROXY_VALUE" ]]; then runtime_args+=(-e "HTTP_PROXY=$HTTP_PROXY_VALUE" -e "HTTPS_PROXY=${HTTPS_PROXY_VALUE:-$HTTP_PROXY_VALUE}"); fi
  runtime_args+=(-e "NO_PROXY=$NO_PROXY_VALUE")
  runtime_args+=(-e "SPRING_DATA_REDIS_HOST=$REDIS_HOST_VALUE" -e "SPRING_DATA_REDIS_USERNAME=$REDIS_USERNAME_VALUE")
  docker run -d --name "$CONTAINER" --restart always \
    --network "$NETWORK" \
    "${port_args[@]}" \
    "${runtime_args[@]}" \
    "${env_args[@]}" \
    -v "$DEPLOY_DIR/config:/app/config:ro" \
    -v "$DEPLOY_DIR/data:/app/data" \
    -v "$DEPLOY_DIR/logs:/app/logs" \
    -v "$DEPLOY_DIR/plugins:/app/plugins" \
    -v "$DEPLOY_DIR/adapter:/app/adapter" \
    -v /etc/localtime:/etc/localtime:ro -v /etc/timezone:/etc/timezone:ro \
    "$image" >/dev/null
}

wait_dependencies() {
  local dep
  for dep in "$MYSQL_DEPENDENCY" "$REDIS_DEPENDENCY"; do
    if [[ "$(docker inspect -f '{{.State.Running}}' "$dep" 2>/dev/null || true)" != "true" ]]; then
      echo "[release] 基础设施容器 $dep 未运行"
      return 1
    fi
  done
  if ! docker network inspect "$NETWORK" >/dev/null 2>&1; then
    echo "[release] Docker 网络 $NETWORK 不存在"
    return 1
  fi
}

wait_ready() {
  for _ in $(seq 1 90); do
    if [[ "$(docker inspect -f '{{.State.Running}}' "$CONTAINER" 2>/dev/null || true)" != "true" ]]; then sleep 2; continue; fi
    if docker logs "$CONTAINER" 2>&1 | grep -q 'Yuni 启动完毕' \
        && curl -fsS --max-time 3 -o /dev/null "http://127.0.0.1:$HTTP_PORT/"; then
      return 0
    fi
    sleep 2
  done
  return 1
}

echo "[release] start $STAMP host=$HOST_IMAGE adapter=$ADAPTER_IMAGE"
docker pull "$HOST_IMAGE"
[[ -s "$DEPLOY_DIR/config/mysql.env" ]] || { echo "[release] 缺少 $DEPLOY_DIR/config/mysql.env"; exit 1; }
[[ -s "$DEPLOY_DIR/config/redis.env" ]] || { echo "[release] 缺少 $DEPLOY_DIR/config/redis.env"; exit 1; }
wait_dependencies || exit 1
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
if [[ -f "$INFRA_SCRIPT" ]]; then
  bash "$INFRA_SCRIPT" backup-mysql || { echo "[release] MySQL 备份失败，终止发布"; exit 1; }
else
  echo "[release] 未找到 $INFRA_SCRIPT，无法在发布前备份 MySQL"
  exit 1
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

if [[ "$ROLLBACK_ENABLED" != "true" ]]; then
  echo "[release] YUNI_ROLLBACK_ENABLED=$ROLLBACK_ENABLED，跳过自动镜像回滚" >&2
  exit 1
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
