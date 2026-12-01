#!/system/bin/sh
# Magisk/KernelSU installer hook. APK уже лежит в system/priv-app и монтируется модулем.
SKIPUNZIP=0

ui_print "- Material Launcher: root system animations"
ui_print "- priv-app permission: CONTROL_REMOTE_APP_TRANSITION_ANIMATIONS"

if [ -f "$MODPATH/system/priv-app/MaterialLauncherKyy/MaterialLauncherKyy.apk" ]; then
  ui_print "- APK найден, priv-app будет установлен после перезагрузки"
else
  ui_print "! APK не найден в модуле."
  ui_print "! Соберите модуль скриптом build-module.sh <path-to-apk>."
fi

set_perm_recursive "$MODPATH/system" 0 0 0755 0644
set_perm "$MODPATH/system/bin/mlk-sysanim" 0 0 0755
