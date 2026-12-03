#!/system/bin/sh
# 一条命令完成：备份数据库 → 装包 → 修正 LSPosed apk_path → 重启岛进程
# 用法：sh /data/local/tmp/eta/install_eta.sh /data/local/tmp/eta/eta-<sha>.apk
APK=$1
[ -z "$APK" ] && { echo "usage: install_eta.sh <apk>"; exit 1; }
[ -f "$APK" ] || { echo "FAIL: $APK 不存在"; exit 1; }
TS=$(date +%m%d-%H%M)
mkdir -p /data/local/tmp/eta/dbbak
if cp /data/data/io.github.mangi.eta/databases/eta.db "/data/local/tmp/eta/dbbak/eta-$TS.db" 2>/dev/null; then
  echo "db backed up: dbbak/eta-$TS.db"
else
  echo "warn: 数据库备份失败（首次安装或路径变化）"
fi
if ! pm install -r -d "$APK"; then echo "FAIL: 安装失败"; exit 1; fi
sh /data/local/tmp/eta/fix_apkpath.sh
IP=$(pidof com.vivo.systemuiplugin:island)
[ -n "$IP" ] && kill -9 "$IP" && echo "island killed: $IP"
sleep 1
am start-service -n com.vivo.systemuiplugin/com.vivo.island.IslandService \
  -a com.vivo.island.action.IslandService >/dev/null 2>&1
sleep 2
echo "island pid: $(pidof com.vivo.systemuiplugin:island)"
