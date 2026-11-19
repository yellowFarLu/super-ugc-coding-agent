# 本地真实依赖栈（无 Docker 时使用本机二进制）
# 用法：./local-stack.sh start|stop|status
set -euo pipefail

MYSQL_BASEDIR="${MYSQL_BASEDIR:-/usr/local/mysql-5.7.17-macos10.12-x86_64}"
MYSQL_DATA="${MYSQL_DATA:-$HOME/.local/share/ugc-assistant/mysql-data}"
REDIS_BIN="${REDIS_BIN:-/opt/anaconda3/bin/redis-server}"
REDIS_CLI="${REDIS_CLI:-/opt/anaconda3/bin/redis-cli}"
REDIS_DIR="${REDIS_DIR:-$HOME/.local/share/ugc-assistant/redis-data}"

start() {
  if ! pgrep -f "mysqld .*--port=3306" >/dev/null 2>&1; then
    "$MYSQL_BASEDIR/bin/mysqld" --daemonize \
      --basedir="$MYSQL_BASEDIR" --datadir="$MYSQL_DATA" \
      --port=3306 --socket=/tmp/ugc-mysql.sock --pid-file=/tmp/ugc-mysql.pid \
      --log-error="$HOME/.local/share/ugc-assistant/mysql.log" --bind-address=127.0.0.1
  fi
  "$MYSQL_BASEDIR/bin/mysql" -uroot -h127.0.0.1 -P3306 \
    -e "CREATE DATABASE IF NOT EXISTS ugc_assistant CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci; CREATE DATABASE IF NOT EXISTS ugc_assistant_test CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;"
  if ! "$REDIS_CLI" -p 6379 ping >/dev/null 2>&1; then
    "$REDIS_BIN" --port 6379 --daemonize yes --dir "$REDIS_DIR" --appendonly yes \
      --logfile "$HOME/.local/share/ugc-assistant/redis.log"
  fi
  status
}

stop() {
  "$MYSQL_BASEDIR/bin/mysqladmin" -uroot -h127.0.0.1 -P3306 shutdown || true
  "$REDIS_CLI" -p 6379 shutdown nosave || true
}

status() {
  "$MYSQL_BASEDIR/bin/mysql" -uroot -h127.0.0.1 -P3306 -e "SELECT VERSION() AS mysql_version;"
  "$REDIS_CLI" -p 6379 ping
}

case "${1:-start}" in
  start) start ;;
  stop) stop ;;
  status) status ;;
  *) echo "usage: $0 start|stop|status" >&2; exit 2 ;;
esac
