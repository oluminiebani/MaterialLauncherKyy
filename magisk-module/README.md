# Root-модуль: системные анимации Material Launcher

Модуль нужен только для **полноценного RemoteAnimation** (морфинг иконки в окно
приложения на уровне `system_server`). Без него лаунчер работает, а вместо
системного перехода использует безопасный `makeClipRevealAnimation`.

## Что делает модуль

- устанавливает `MaterialLauncherKyy.apk` в `/system/priv-app/MaterialLauncherKyy`;
- добавляет allowlist `/system/etc/permissions/privapp-permissions-com.kyy.launcher.xml`
  с `android.permission.CONTROL_REMOTE_APP_TRANSITION_ANIMATIONS`;
- кладёт helper `/system/bin/mlk-sysanim` для `settings put global` animation scale.

## Сборка

1. Соберите release APK:
   ```bash
   ./gradlew assembleRelease
   ```
2. Соберите zip модуля:
   ```bash
   ./magisk-module/build-module.sh app/build/outputs/apk/release/app-release.apk
   ```
3. Установите `magisk-module/MaterialLauncherKyy-root-anim.zip` в Magisk /
   KernelSU / APatch и перезагрузите устройство.

> Важно: APK в модуле и уже установленный APK должны быть подписаны одним ключом.
> Если подписи отличаются, удалите старую версию лаунчера перед установкой модуля.

## Проверка

```bash
su -c 'dumpsys package com.kyy.launcher | grep CONTROL_REMOTE'
su -c 'mlk-sysanim status'
```

После перезагрузки откройте **Настройки → Root и системные анимации**,
выдайте root и включите «Привилегированный RemoteAnimation».

## Ограничения

`RemoteAnimation` перехватывает запуск приложения из лаунчера. Жест «Домой» и
`RecentsAnimation` принадлежат системному launcher/Quickstep; обычный APK не
может их перехватить. Для закрытия используется собственная анимация лаунчера и
системный fallback, поэтому навигация не ломается.
