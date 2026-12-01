# Material Launcher

Лаунчер для Android в стиле Material You: настраиваемые цвета, формы иконок, папки, свободная расстановка иконок и плавные анимации запуска.

*English: a Material You style Android home launcher written in Kotlin and Jetpack Compose. Open source under the MIT license.*

## Возможности

- Динамические цвета Material You (Android 12+), светлая и тёмная темы, выбор акцентного цвета, стиль палитры и контраст
- Формы иконок, тематическая перекраска иконок, поддержка наборов иконок (Nova, ADW, Apex)
- Главный экран с настраиваемой сеткой, несколько страниц, док
- Папки разных размеров, перенос иконок жестом
- DIY-режим: иконки можно ставить в любое место экрана
- Виджеты часов и даты, добавление любых системных виджетов
- Меню приложений (шторка), быстрые действия и ярлыки приложений
- Выбор обоев
- Анимации запуска приложений и разблокировки, скорость настраивается
- **Root-режим**: KernelSU / Magisk / APatch, системные `RemoteAnimation`-переходы,
  синхронизация `window/transition/animator_duration_scale`, безопасный fallback без root

## Root-режим и системные анимации

Лаунчер умеет работать без root, но с root (KernelSU, Magisk, APatch) включается
более глубокая интеграция с `WindowManager`:

1. Откройте **Настройки → Root и системные анимации**.
2. Нажмите **«Выдать root-права»** и разрешите запрос в менеджере root.
3. Включите **«Включить root-интеграцию»**.
4. Для настоящего системного морфинга «иконка → окно приложения» установите
   companion-модуль из [`magisk-module/`](magisk-module/README.md) и включите
   **«Привилегированный RemoteAnimation»**. Модуль ставит лаунчер в `priv-app` и
   выдаёт `CONTROL_REMOTE_APP_TRANSITION_ANIMATIONS`.
5. При необходимости включите синхронизацию animation scale и задайте скорость
   системных анимаций (50–150 %).

Что происходит на уровне системы:

- `RootManager` асинхронно проверяет `su`, определяет KernelSU/Magisk/APatch и
  выполняет команды вне UI-потока;
- при наличии priv-app разрешения `RemoteAnimation` создаёт
  `RemoteAnimationAdapter` через hidden API, принимает `RemoteAnimationTarget[]`
  от `system_server` и анимирует `SurfaceControl`-leash (scale, position, alpha,
  corner radius);
- если root/разрешения нет или hidden API изменился, используется
  `ActivityOptions.makeClipRevealAnimation`, затем обычный запуск — без крашей;
- animation scale применяются через `settings put global` (или helper
  `/system/bin/mlk-sysanim` из модуля) и восстанавливаются одной кнопкой.

> Полный перехват жеста «Домой»/`RecentsAnimation` требует роли системного
> launcher/Quickstep. Обычный APK использует собственный overlay закрытия и
> системный fallback, поэтому жестовая навигация продолжает работать.
>
> APK в модуле должен быть подписан тем же ключом, что и установленный лаунчер.

## Сборка

```bash
./gradlew testDebugUnitTest assembleDebug
./gradlew assembleRelease
```

Модуль для root:

```bash
./magisk-module/build-module.sh app/build/outputs/apk/release/app-release.apk
```

## Установка

Готовые APK лежат в разделе **Releases**. Скачайте `MaterialLauncher-release.apk`, установите и выберите приложение лаунчером по умолчанию.

Требуется Android 8.0 (API 26) или новее.

## Лицензия

[MIT](LICENSE)
