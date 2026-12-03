#!/bin/bash
# ============================================================
# ugc-coding-agent 一键启动脚本（editor-host + 前端 dev + 后端）
# 用法: ./start.sh [--rebuild] [--no-frontend]
#   --rebuild     强制重新编译后端（默认仅在 jar 缺失或源码更新时构建）
#   --no-frontend 不启动前端 dev server（5173 已由其他方式托管时使用）
# 特性:
#   - 自动加载根目录 .env（含 DASHSCOPE_API_KEY），未配置密钥时后端如实 MODEL_NOT_CONFIGURED
#   - 幂等：端口已被占用则跳过该组件
#   - 停止请用 ./stop.sh（按端口→PID 精确停止，不按进程名误杀）
#   - nohup 后台运行，关闭终端不影响
# ============================================================
set -euo pipefail
cd "$(dirname "$0")"
ROOT="$(pwd)"
LOG_DIR="$ROOT/logs"
mkdir -p "$LOG_DIR"

REBUILD=false
NO_FRONTEND=false
for arg in "$@"; do
  case "$arg" in
    --rebuild)     REBUILD=true ;;
    --no-frontend) NO_FRONTEND=true ;;
    *) echo "未知参数: $arg（支持: --rebuild / --no-frontend）"; exit 1 ;;
  esac
done

# ------------------------------------------------------------
# 加载 .env（set -a 导出所有变量，供后端/前端子进程继承）
# ------------------------------------------------------------
ENV_FILE="$ROOT/.env"
if [ -f "$ENV_FILE" ]; then
  set -a; . "$ENV_FILE"; set +a
  echo "==> 已加载 .env"
else
  echo "⚠️  未找到 .env，将使用默认值；未配置 DASHSCOPE_API_KEY 时对话返回 MODEL_NOT_CONFIGURED"
  echo "   可执行: cp .env.example .env 后填入密钥"
fi

# 默认值与已知错配修正（.env 未覆盖时生效）
export SERVER_PORT="${SERVER_PORT:-8080}"
export EDITOR_WS_URL="${EDITOR_WS_URL:-ws://127.0.0.1:7171/editor}"
# editor-host 从 process.env.EDITOR_PORT 读取端口，必须 export 才能传递给子进程
export EDITOR_PORT="${EDITOR_PORT:-7171}"
export EDITOR_PROJECT_DIR="${EDITOR_PROJECT_DIR:-$ROOT/editor-host/workspace}"
FRONTEND_PORT="${FRONTEND_PORT:-5173}"
BACKEND_JAR="$ROOT/backend/target/code-assistant-0.1.0.jar"

# ------------------------------------------------------------
# 工具函数
# ------------------------------------------------------------
# 仅以「监听端口」判定服务在跑，避免已连接客户端（如后端 WS 连 editor-host）造成误判
is_running() { lsof -nP -tiTCP:"$1" -sTCP:LISTEN >/dev/null 2>&1; }

wait_for_port() {
  local port=$1 name=$2 timeout=${3:-30}
  for i in $(seq 1 "$timeout"); do
    if is_running "$port"; then echo "  ✅ $name (port $port) 已就绪"; return 0; fi
    sleep 1
  done
  echo "  ❌ $name (port $port) 启动超时（${timeout}s）"; return 1
}

# 跨平台 mtime：macOS stat -f %m，Linux stat -c %Y
if stat -f %m . >/dev/null 2>&1; then STAT_MTIME="stat -f %m"; else STAT_MTIME="stat -c %Y"; fi

# 定位 JDK（Spring Boot 3.5 需 17+，本项目用 21 构建）
locate_java() {
  if [ -n "${JAVA_HOME:-}" ] && [ -x "$JAVA_HOME/bin/java" ]; then echo "$JAVA_HOME/bin/java"; return 0; fi
  local c
  for c in \
    "$HOME"/.local/jdks/jdk-21*/Contents/Home/bin/java \
    "$(/usr/libexec/java_home -v 21 2>/dev/null)/bin/java"; do
    [ -x "$c" ] && { echo "$c"; return 0; }
  done
  command -v java 2>/dev/null && return 0
  return 1
}

# 后端是否需要构建：--rebuild / jar 缺失 / 源码比 jar 新
backend_needs_build() {
  [ "$REBUILD" = true ] && { echo "  🔧 --rebuild 指定，强制构建"; return 0; }
  [ ! -f "$BACKEND_JAR" ] && { echo "  🔧 后端 jar 不存在，执行构建"; return 0; }
  local jar_ts src_ts
  jar_ts=$($STAT_MTIME "$BACKEND_JAR")
  src_ts=$(find "$ROOT/backend/src" -type f -name '*.java' -print0 2>/dev/null \
           | xargs -0 $STAT_MTIME 2>/dev/null | sort -nr | head -1)
  [ -z "$src_ts" ] && return 1
  if [ "$src_ts" -gt "$jar_ts" ]; then echo "  🔧 检测到后端源码更新，重新构建"; return 0; fi
  return 1
}

build_backend() {
  echo "  🏗️  构建后端 (mvnw package -DskipTests) ..."
  ( cd "$ROOT/backend" && ./mvnw -q -DskipTests package ) || { echo "  ❌ 后端构建失败"; return 1; }
  echo "  ✅ 后端构建完成"
}

start_bg() {
  # $1=工作目录 $2=启动命令串 后续参数=日志文件
  local dir=$1 log=$2; shift 2
  ( cd "$dir" && nohup "$@" > "$log" 2>&1 & )
  disown 2>/dev/null || true
}

# ------------------------------------------------------------
# 0. 真实持久化依赖（MySQL + Redis）
#    与 wiki-Agent 一致：先拉起本地中间件；起不来就显式失败，绝不以降级模式启动。
# ------------------------------------------------------------
echo ""
echo "==> 检查持久化依赖 (MySQL/Redis) ..."
if is_running 3306 && is_running 6379; then
  echo "  ⏭️  MySQL/Redis 已在运行"
else
  echo "  启动本地 MySQL/Redis ..."
  if ! bash "$ROOT/deploy/local-stack.sh" start; then
    echo "  ❌ MySQL/Redis 启动失败；持久化不允许降级，终止启动"
    exit 1
  fi
  if ! is_running 3306 || ! is_running 6379; then
    echo "  ❌ MySQL/Redis 未就绪；持久化不允许降级，终止启动"
    exit 1
  fi
fi

# ------------------------------------------------------------
# 1. editor-host (port 7171)
# ------------------------------------------------------------
echo ""
echo "==> 启动 editor-host (port $EDITOR_PORT) ..."
if is_running "$EDITOR_PORT"; then
  echo "  ⏭️  已在运行，跳过"
else
  start_bg "$ROOT/editor-host" "$LOG_DIR/editor-host.log" npm start
  wait_for_port "$EDITOR_PORT" "editor-host" 20 || { echo "  📋 日志: tail -20 $LOG_DIR/editor-host.log"; exit 1; }
fi

# ------------------------------------------------------------
# 2. 前端 dev server (port 5173)
# ------------------------------------------------------------
if [ "$NO_FRONTEND" = true ]; then
  echo ""; echo "==> 跳过前端 (--no-frontend)"
else
  echo ""; echo "==> 启动前端 dev server (port $FRONTEND_PORT) ..."
  if is_running "$FRONTEND_PORT"; then
    echo "  ⏭️  已在运行，跳过"
  else
    start_bg "$ROOT/frontend" "$LOG_DIR/frontend.log" npm run dev
    wait_for_port "$FRONTEND_PORT" "frontend" 30 || { echo "  📋 日志: tail -20 $LOG_DIR/frontend.log"; exit 1; }
  fi
fi

# ------------------------------------------------------------
# 3. 后端 (port 8080) —— 此时 DASHSCOPE_API_KEY 已在环境中
# ------------------------------------------------------------
echo ""; echo "==> 启动后端 (port $SERVER_PORT) ..."
if is_running "$SERVER_PORT"; then
  EXISTING=$(lsof -ti:"$SERVER_PORT" | head -1)
  echo "  ⚠️  端口 $SERVER_PORT 已被占用 (PID $EXISTING)，后端可能已在运行"
  echo "     如需重启请先执行: ./stop.sh backend"
else
  if backend_needs_build; then build_backend || exit 1; fi
  JAVA_BIN=$(locate_java) || { echo "  ❌ 未找到 java（可设置 JAVA_HOME）"; exit 1; }
  echo "  使用 JDK: $("$JAVA_BIN" -version 2>&1 | head -1)"
  if [ -n "${DASHSCOPE_API_KEY:-}" ]; then
    echo "  🔑 DASHSCOPE_API_KEY 已配置（LLM 对话可用）"
  else
    echo "  ⚠️  DASHSCOPE_API_KEY 未配置（对话将返回 MODEL_NOT_CONFIGURED）"
  fi
  nohup "$JAVA_BIN" -Xms256m -Xmx768m -jar "$BACKEND_JAR" > "$LOG_DIR/backend.log" 2>&1 &
  BPID=$!
  disown 2>/dev/null || true
  echo "  后端 PID: ${BPID}，日志: $LOG_DIR/backend.log"
  echo "  等待就绪（最多 90s）..."
  READY=false
  for i in $(seq 1 90); do
    H=$(curl -s "http://127.0.0.1:$SERVER_PORT/actuator/health" 2>/dev/null || true)
    if echo "$H" | grep -q '"status":"UP"'; then
      echo ""; echo "✅ 后端启动成功 (health: $H)"; READY=true; break
    fi
    sleep 1
  done
  if [ "$READY" != true ] || ! is_running "$SERVER_PORT"; then
    echo "  ❌ 后端未就绪，查看日志: tail -40 $LOG_DIR/backend.log"; exit 1
  fi
fi

echo ""
echo "==> 访问地址"
echo "   前端面板: http://127.0.0.1:$FRONTEND_PORT/"
echo "   后端健康: http://127.0.0.1:$SERVER_PORT/actuator/health"
echo "   查看日志: tail -f $LOG_DIR/backend.log"
