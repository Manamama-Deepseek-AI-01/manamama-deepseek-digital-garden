#!/data/data/com.termux/files/usr/bin/bash
# lsposed_scope.sh — enable an Xposed module and scope it to packages, without the GUI.
#
# LSPosed's manager is a front-end over one SQLite file:
#   /data/adb/lspd/config/modules_config.db
#     modules(module_pkg_name, apk_path, enabled)
#     scope(mid, app_pkg_name, user_id)
#
# Usage:
#   sudo ./lsposed_scope.sh <module.pkg> <scope.pkg> [<scope.pkg> …]
#   sudo ./lsposed_scope.sh --disable <module.pkg>
#   sudo ./lsposed_scope.sh --list
#   sudo ./lsposed_scope.sh --touch <module.pkg>     # make the daemon re-read it
#
# Tested with LSPosed 1.9.2 (legacy module API) on Android 11; the Vector fork
# uses the same database shape. Root is required for every write, so run it
# under sudo (Termux's sudo is real Android root) — the script checks.
#
# Why "--touch": the LSPosed daemon caches the module list at start. A row you
# write by hand is not noticed until a `pm install -r` of the module or a reboot;
# the symptom is a module that is enabled, scoped, and never logged as loading.

set -u

DB=/data/adb/lspd/config/modules_config.db

die() { echo "error: $*" >&2; exit 1; }

usage() { awk 'NR>1 { if (/^#/) { sub(/^# ?/, ""); print } else exit }' "$0"; }

case "${1:-}" in
  -h|--help) usage; exit 0 ;;
  "")        usage; exit 1 ;;
esac

[ "$(id -u)" = 0 ] || die "must run as root (Termux: sudo $0 …)"
command -v sqlite3 >/dev/null || die "sqlite3 not found"
[ -f "$DB" ] || die "no LSPosed database at $DB (is LSPosed installed and booted once?)"

# single quotes are the only string delimiter in SQL; refuse rather than mangle
sql_q() { case "$1" in *"'"*) die "refusing package name containing a quote: $1";; esac; printf "%s" "$1"; }

apk_path() {  # -> /data/app/…/base.apk, or empty
  pm path "$1" 2>/dev/null | sed -n 's/^package://p' | head -1
}

ensure_tables() {
  sqlite3 "$DB" "create table if not exists modules (
      mid integer primary key autoincrement,
      module_pkg_name text not null unique,
      apk_path text not null,
      enabled boolean default 0 check (enabled in (0,1)));
    create table if not exists scope (
      mid integer, app_pkg_name text not null, user_id integer not null,
      primary key (mid, app_pkg_name, user_id));
    create table if not exists configs (
      module_pkg_name text not null, user_id integer not null, \`group\` text not null,
      \`key\` text not null, data blob not null,
      primary key (module_pkg_name, user_id, \`group\`, \`key\`));" \
    || die "cannot write $DB"
}

list_all() {
  echo "== modules"
  sqlite3 -header -column "$DB" \
    "select mid, module_pkg_name, enabled, apk_path from modules order by mid;"
  echo "== scope"
  sqlite3 -header -column "$DB" \
    "select s.mid, m.module_pkg_name, s.app_pkg_name, s.user_id
       from scope s left join modules m on m.mid = s.mid order by s.mid;"
}

touch_module() {  # reinstall in place so the daemon re-reads the module list
  local apk; apk=$(apk_path "$1")
  [ -n "$apk" ] || die "module $1 is not installed"
  pm install -r "$apk" >/dev/null && echo "reinstalled $1 (daemon will re-read)"
}

[ $# -ge 1 ] || { usage; exit 1; }

case "$1" in
  --list)    list_all; exit 0 ;;
  --disable) [ $# -eq 2 ] || die "--disable takes one package"
             pkg=$(sql_q "$2")
             sqlite3 "$DB" "update modules set enabled=0 where module_pkg_name='$pkg';"
             echo "disabled $pkg"; exit 0 ;;
  --touch)   [ $# -eq 2 ] || die "--touch takes one package"
             touch_module "$2"; exit 0 ;;
esac

MOD=$1; shift
MOD_SQL=$(sql_q "$MOD")
APK=$(apk_path "$MOD")
[ -n "$APK" ] || die "$MOD is not installed (pm path returned nothing)"

ensure_tables
sqlite3 "$DB" "insert or replace into modules(module_pkg_name, apk_path, enabled)
               values('$MOD_SQL', '$(sql_q "$APK")', 1);" || die "insert into modules failed"
MID=$(sqlite3 "$DB" "select mid from modules where module_pkg_name='$MOD_SQL';")
[ -n "$MID" ] || die "no mid for $MOD"

for SCOPE in "$@"; do
  S=$(sql_q "$SCOPE")
  sqlite3 "$DB" "insert or replace into scope(mid, app_pkg_name, user_id)
                 values($MID, '$S', 0);" || die "insert into scope failed for $SCOPE"
  echo "scoped module #$MID ($MOD) -> $SCOPE (user 0)"
done

touch_module "$MOD"
echo
list_all
echo
echo "Now force-stop the scoped app so the hook attaches in a fresh process:"
for SCOPE in "$@"; do echo "  sudo /system/bin/am force-stop $SCOPE"; done
