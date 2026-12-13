SKIPUNZIP=1

ui_print "- 正在解压模块文件..."
unzip -o "$ZIPFILE" "module.prop" -d "$MODPATH" >&2

[ "$ARCH" = "arm64" ] && [ "$IS64BIT" = "true" ] || abort "! 本包仅支持 arm64 设备与 64 位宿主"
mkdir -p "$MODPATH/zygisk"
unzip -p "$ZIPFILE" "lib/arm64-v8a/libqfun_zygisk.so" > "$MODPATH/zygisk/arm64-v8a.so" || abort "! 无法提取 arm64 Zygisk 库"
[ -s "$MODPATH/zygisk/arm64-v8a.so" ] || abort "! arm64 Zygisk 库为空"
# Drop the obsolete module-owned 32-bit loader when upgrading a dual-ABI module.
rm -f "$MODPATH/zygisk/armeabi-v7a.so"

ui_print "- 正在部署 module.apk..."
cp -af "$ZIPFILE" "$MODPATH/module.apk" || abort "! 部署 module.apk 失败"
cmp -s "$ZIPFILE" "$MODPATH/module.apk" || abort "! module.apk 内容校验失败"
BUILD_ID=$(sed -n 's/^buildId=//p' "$MODPATH/module.prop")
ui_print "- Zygisk 载荷构建: $BUILD_ID"
ui_print "- 模块载荷与安装包内容一致"

ui_print "- 正在安装 QFun 应用程序..."
pm install -r "$MODPATH/module.apk" || ui_print "! 自动安装应用失败，请随后手动安装"

ui_print "- 正在解压支持文件..."
unzip -o "$ZIPFILE" "webroot/*" -d "$MODPATH" >&2 2>/dev/null
unzip -o "$ZIPFILE" "uninstall.sh" -d "$MODPATH" >&2 2>/dev/null
unzip -o "$ZIPFILE" "action.sh" -d "$MODPATH" >&2 2>/dev/null

OLD_CONFIG="/data/adb/modules/$MODID/target_config.json"
if [ -f "$OLD_CONFIG" ]; then
    ui_print "- 发现已有目标配置，正在迁移..."
    cp -af "$OLD_CONFIG" "$MODPATH/target_config.json"
else
    ui_print "- 初始化默认目标配置..."
    cat << 'EOF' > "$MODPATH/target_config.json"
{
  "version": 1,
  "targets": [
    {
      "packageName": "com.tencent.mobileqq",
      "userId": 0,
      "enabled": true
    },
    {
      "packageName": "com.tencent.tim",
      "userId": 0,
      "enabled": true
    }
  ]
}
EOF
fi

set_perm_recursive "$MODPATH" 0 0 0755 0644
set_perm_recursive "$MODPATH/zygisk" 0 0 0755 0755
set_perm "$MODPATH/module.apk" 0 0 0644
set_perm "$MODPATH/target_config.json" 0 0 0644
[ -f "$MODPATH/uninstall.sh" ] && set_perm "$MODPATH/uninstall.sh" 0 0 0755
[ -f "$MODPATH/action.sh" ] && set_perm "$MODPATH/action.sh" 0 0 0755
ui_print "- Zygisk 模块更新完成，请重启设备后测试"
ui_print "- 后续更新请在 Root 管理器中安装本 APK；只更新安卓应用不会替换 Zygisk 载荷"
