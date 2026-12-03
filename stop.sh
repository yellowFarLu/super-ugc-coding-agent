#!/bin/bash
# ============================================================
# 精确停止 ugc-coding-agent（按端口→PID 映射，不按进程名误杀）
# 用法: ./stop.sh [backend|editor|frontend|all]   默认 all
# ============================================================
set -euo pipefail
cd "$(dirname "$0")"

# 加载 .env 以尊重其中的端口覆盖（缺省回退默认值）
if [ -f ".env" ]; then set -a; . ./.env; set +a; fi

SERVER_PORT="${SERVER_PORT:-8080}"
EDITOR_PORT="${EDITOR_PORT:-7171}"
FRONTEND_PORT="${FRONTEND_PORT:-5173}"

stop_port() {
  local port=$1 name=$2
  local pids
  # 只取监听该端口的进程，避免 lsof -ti:port 同时匹配到已连接的客户端（如后端 WS 连 editor-host）
  pids=$(lsof -nP -tiTCP:"$port" -sTCP:LISTEN 2>/dev/null || true)
  if [ -z "$pids" ]; then echo "  ⏭️  $name (port $port) 未运行"; return 0; fi
  echo "  停止 $name (port $port), PID: $(echo "$pids" | tr '\n' ' ')"
  echo "$pids" | xargs kill 2>/dev/null || true
  for i in $(seq 1 15); do
    lsof -nP -tiTCP:"$port" -sTCP:LISTEN >/dev/null 2>&1 || { echo "  ✅ $name 已停止"; return 0; }
    sleep 1
  done
  echo "  ⚠️  $name 15s 内未退出，强制 SIGKILL"
  lsof -nP -tiTCP:"$port" -sTCP:LISTEN 2>/dev/null | xargs kill -9 2>/dev/null || true
}

TARGET="${1:-all}"
case "$TARGET" in
  backend)  stop_port "$SERVER_PORT" "后端" ;;
  editor)   stop_port "$EDITOR_PORT" "editor-host" ;;
  frontend) stop_port "$FRONTEND_PORT" "前端" ;;
  all)
    stop_port "$SERVER_PORT" "后端"
    stop_port "$EDITOR_PORT" "editor-host"
    stop_port "$FRONTEND_PORT" "前端"
    ;;
  *) echo "usage: $0 [backend|editor|frontend|all]" >&2; exit 2 ;;
esac
