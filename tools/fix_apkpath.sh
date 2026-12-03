#!/system/bin/sh
# 装包后修正 LSPosed(Aevix) 模块表里过期的 apk_path。
# 背景：每次 pm install -r 都会换 /data/app/~~xxx 目录，而 Aevix 不会自动刷新
# modules_config.db 的 apk_path；路径过期后重启时它读不到模块 APK 的 scope.list，
# scope 会被 prune 回 system/systemui 两项，原子岛直接失效。
# 这里用 toybox grep -abo 定位旧路径的字节偏移，等长替换写回，不依赖 sqlite3。
DB=/data/adb/lspd/config/modules_config.db
PKG=io.github.mangi.eta
NEW=$(pm path $PKG 2>/dev/null | sed 's/^package://')
[ -z "$NEW" ] && { echo "FAIL: pm path 为空"; exit 1; }
LINE=$(toybox grep -aboE "/data/app/~~[A-Za-z0-9_=-]+/${PKG}-[A-Za-z0-9_=-]+/base\.apk" "$DB" 2>/dev/null | head -1)
[ -z "$LINE" ] && { echo "FAIL: 数据库里找不到旧路径"; exit 1; }
OFF=${LINE%%:*}
OLD=${LINE#*:}
if [ "$OLD" = "$NEW" ]; then echo "OK: 已经是 $NEW"; exit 0; fi
if [ ${#OLD} -ne ${#NEW} ]; then
  echo "FAIL: 长度不一致 old=${#OLD} new=${#NEW}，需要手工处理"
  exit 2
fi
rm -f "$DB-journal" "$DB-wal" "$DB-shm"
printf '%s' "$NEW" | toybox dd of="$DB" bs=1 seek="$OFF" conv=notrunc 2>/dev/null
CHK=$(toybox grep -aboE "/data/app/~~[A-Za-z0-9_=-]+/${PKG}-[A-Za-z0-9_=-]+/base\.apk" "$DB" 2>/dev/null | head -1)
CHK=${CHK#*:}
if [ "$CHK" = "$NEW" ]; then
  echo "FIXED: $NEW"
  # 绝对不能把 $DB 自己作为 restore 的源：daemon 会先删目标再写入，
  # 传自身路径的结果是把配置库整个删掉（实测过，scope 全丢）。用副本喂它。
  cp "$DB" /data/local/tmp/eta/.reload.db
  /data/adb/lspd/cli db restore /data/local/tmp/eta/.reload.db >/dev/null 2>&1 && echo "daemon reloaded"
  rm -f /data/local/tmp/eta/.reload.db
else
  echo "FAIL: 写入后校验不一致 ($CHK)"; exit 3
fi
