# CLAUDE.md

WTube: личный YouTube-клиент для Android (Kotlin, Jetpack Compose). Перекрывает `projects/CLAUDE.md`, который про моды.
Работа идёт по `Plan.md`.

## Сборка и установка
- JDK для Gradle: `JAVA_HOME=/opt/android-studio/jbr` (системный java — 8, не подходит).
- Сборка: `JAVA_HOME=/opt/android-studio/jbr ./gradlew assembleDebug > build.log 2>&1; tail -n 40 build.log`. Ошибки искать через `grep -nE 'e: |error:|FAILURE' build.log`.
- Релизный APK для телефона: `assembleRelease` → `app/build/outputs/apk/release/app-release.apk` (пакет `dev.wahha.wtube`). Подпись ключом из `~/.android/keystores/wtube-release.jks`, путь и пароль в `~/.gradle/gradle.properties`; без них release собирается неподписанным. Ключ не терять и не пересоздавать: другой ключ = обновление не встанет.
- Release собирается с R8 (`app/proguard-rules.pro`, без обфускации). Новая библиотека или рефлексия — смоук именно release-сборки: R8 ломает то, что ищут по имени (protobuf-lite в extractor, Rhino).
- Baseline Profile: модуль `:baselineprofile`, профиль в `app/src/release/generated/baselineProfiles/` (в git). После крупных изменений UI перегенерировать `./gradlew :app:generateBaselineProfile` (нужен эмулятор и сеть, ~7 мин).
- Установка на телефон: та же команда с `installDebug`. Debug-сборка ставится как `dev.wahha.wtube.debug` рядом с релизной.
- SDK: `~/Android/Sdk` (путь в `local.properties`, файл не в git). adb: `~/Android/Sdk/platform-tools/adb`.

## Тесты
- JVM: `./gradlew testDebugUnitTest` (форматирование, выбор потоков, URL googlevideo, разбор InnerTube на фикстурах `src/test/resources/innertube/` и смоук extractor по сети). `AccountSmokeTest` идёт только с `WTUBE_COOKIES=<строка Cookie или путь к cookies.txt>`. Упал `ExtractorSmokeTest` — YouTube что-то поменял, обновлять NewPipeExtractor.
- На эмуляторе: `./gradlew :app:connectedDebugAndroidTest` (`AppTest`, по сети). После прогона Gradle удаляет приложение вместе с историей — заново `installDebug`.
- Результаты: `app/build/test-results/testDebugUnitTest/*.xml`, `app/build/outputs/androidTest-results/connected/**/*.xml` (grep по `<testsuite`/`<failure`).

## Устройство
- `data/Settings.kt`: настройки в DataStore, зеркало в `Settings.current` (StateFlow) для синхронного чтения плеером и UI; стекло включается через `LocalLiquidGlass`.
- `data/`: `YouTube` (всё через NewPipeExtractor, шортсы отфильтрованы здесь; главная без входа или при пустой/упавшей ленте аккаунта — `recommendations` по локальной истории, категории-киоски пользователю не нравятся), `Http` (один OkHttp), `History` (локальная история и позиции, JSON), `Format` (числа и даты по-русски).
- `data/account/`: `Account` (сессия = cookies youtube.com + `authUser`/`pageId`, запечатана `Vault` — AES-GCM ключом Android Keystore, свой DataStore `account`; `expired` при 401/403 или `loggedOut`), `Cookies` (разбор строки и cookies.txt, `SAPISIDHASH`). Cookies и ответы с ними никогда не логировать.
- `data/innertube/`: `InnerTube` (POST `youtubei/v1/*` как WEB-клиент, контекст и версия клиента из extractor; без сессии — анонимно), `FeedParser` (обход всего дерева ответа, элементы разбирают item-экстракторы NewPipe, шортсы и реклама вырезаются поддеревьями), `Feeds` (ленты аккаунта; курсор — `Page` с url `wtube:innertube`). Ленты никогда не обновляются сами — только по действию пользователя (капча).
- `hl` в теле InnerTube — только язык (`en`): локаль extractor `en-<регион>`, а на `hl=en-RU` YouTube отвечает 400 INVALID_ARGUMENT на всё (из-за этого в 0.4–0.5.2 не работали вход и все ленты аккаунта).
- Действия аккаунта (0.5): `data/innertube/Actions` (лайк, подписка, плейлисты, комментарии, пинги статистики), `WatchParser` (состояние видео из `next`, комментарии из сущностей `frameworkUpdates`, «Сохранить в…», ссылки статистики со страницы `watch`). В UI — оптимистично через `launchAction` (`ui/components/AccountActions.kt`, свой scope: закрытие листа не отменяет запрос), откат и тост через `Notices`. Просмотры в историю YouTube шлёт `player/WatchReporter` из сервиса.
- Вход: `ui/account/LoginScreen` — WebView Google, cookies забираются, когда страница вернулась на youtube.com, затем WebView чистится; запасной вход — вставка Cookie/cookies.txt. Панель вкладок на экране входа спрятана (кнопки Google внизу).
- `download/`: `Downloads` (список в `downloads.json`, файлы в `getExternalFilesDir` Movies/Music `WTube`), `DownloadService` (foreground dataSync: куски по `range`, склейка H.264 + AAC через `MediaMuxer`). Скачанное плеер играет из файла: `PlaybackService.mediaItem` даёт `file://`, `YoutubeMediaSourceFactory` играет его без extractor.
- Журнал ошибок: `data/ErrorLog.kt` (падения в файл + logcat своего процесса при «Поделиться»). Новые `Log` пишут в него сами; ссылки googlevideo и cookies в журнал не попадают (`ErrorLog.redact`), но и в logcat их не писать.
- Расширения: `data/Community.kt` (SponsorBlock по префиксу SHA-256, Return YouTube Dislike), пропуск сегментов — `player/SegmentSkipper` в сервисе.
- Скрытое (0.10): `data/Hidden.kt` — «Не интересно» и «Не рекомендовать канал», только на телефоне. Фильтр `HiddenItems.allows` — в местах рекомендаций (главная, поиск, похожие, «следующее» и автовоспроизведение), не в подписках, каналах, плейлистах и истории.
- Расшифровка: `data/Transcript.kt` читает дорожку субтитров в `fmt=json3`; `get_transcript` InnerTube без PO-токена отвечает 400 FAILED_PRECONDITION. «Самые пересматриваемые» — `Watch.heatmap` из ответа `next` (есть и без входа).
- `player/`: `PlaybackService` (MediaSessionService, владеет ExoPlayer), `YoutubeMediaSourceFactory` (сливает манифесты extractor в один DASH), `YoutubeRequests` (range/rn/POST для googlevideo), `PlayerConnection` (MediaController и Compose-состояние).
- Всё, что должно работать в фоне, живёт в `PlaybackService`: скорость и предпочтения дорожек из Settings (UI пишет в Settings, сервис применяет), таймер сна и автовоспроизведение (`player/Autoplay.kt` — общие объекты процесса для сервиса и UI), статистика через custom command. Ручной выбор качества, дубляжа и субтитров — override, сбрасывается при смене видео.
- Субтитры: `SingleSampleMediaSource` на дорожку + `MergingMediaSource`, текст-рендерер в legacy-режиме (`SubtitleRenderersFactory`), рисуем сами (`SubtitleOverlay`). `MergingMediaSource` дописывает к `Format.id` префикс `"N:"` — вид дорожки читать через `subtitleKind`. Автоперевод (`tlang`) Google часто режет 429: `SubtitleDataSource` отдаёт пустой WebVTT, чтобы видео не падало.
- Контроллер шлёт в сессию только `mediaId` = id видео; `StreamInfo` к этому моменту уже в кэше `YouTube` (его кладёт `VideoViewModel`), фабрика источников читает кэш синхронно.
- Экран видео — не маршрут NavHost, а шторка `ui/video/PlayerSheet.kt` поверх приложения: `PlayerSheetState.progress` (0 — страница, 1 — мини-плеер) ведут свайпы, предиктивный «назад» и тапы; от него же зависят размер видео, панель вкладок и затемнение. `VideoViewModel` один на активность (`open(id)`), страницы открываются через `LocalNavigator` и сначала сворачивают шторку.
- Открытие из карточки: `Navigator.openVideo(id, from)` с `VideoOrigin` (место превью в окне, берётся у `ThumbnailAnchor` в момент тапа) → `PlayerSheetState.expandFrom`: отдельный `launch` (1 у карточки, 0 на месте) поверх `progress = 0`; любой жест отменяет его, и страница просто встаёт на место.
- Жесты шторки решают, чей жест, в момент касания (`awaitEachGesture` + проверка `progress`), а ключи `pointerInput` не зависят от прогресса: смена ключа посреди перетаскивания обрывает жест, и шторка застревает на полпути. По той же причине стекло мини-плеера — отдельный дочерний слой, а не модификатор контейнера.
- Полноэкранный режим (`ui/video/Fullscreen.kt`, `FullscreenPanels.kt`): лист или диалог, открытый поверх полноэкранного видео, — отдельное окно, в нём системные панели снова видны. Новый такой лист: первой строкой содержимого `ImmersiveDialog()` (работает внутри `LocalFullscreen`). Ориентацию ведут `orientationLock` и `uprightFullscreen` в `PlayerSheet`, блокировку снимает `ReleaseOrientationLock`.
- Видео рисуется в `TextureView` (`SURFACE_TYPE_TEXTURE_VIEW`): SurfaceView не слушается скругления и обрезки шторки.
- Extractor инициализирован на английском (YouTube отдаёт часть дат по-английски при любом `hl`, extractor разбирает английские шаблоны); показываем даты и числа сами через `Format.kt`. Слова там в Kotlin ради JVM-тестов — исключение из правила strings.xml.
- Ресурсы приложения всегда русские (`MainActivity.attachBaseContext`), иначе на английском телефоне ломаются склонения plurals.

## Стек
- Версии только в `gradle/libs.versions.toml`. AGP 9 со встроенным Kotlin: плагин `kotlin-android` не подключать.
- Цвета и типографика только из `MaterialTheme` (`ui/theme`), без захардкоженных цветов на экранах. Тема только тёмная.
- Стили текста темы несут свой цвет (как в SimpMusic) и перебивают цвет содержимого: текст внутри `Button` красить явно `color = LocalContentColor.current`, иначе он серый на голубом.
- Строки интерфейса на русском в `res/values/strings.xml`. Шрифт по умолчанию Inter (с 0.8; Montserrat пользователю показался крупным), выбор шрифта и размера в Настройках — `ui/theme/Type.kt`; размеры текста только из темы, иначе не слушаются настройки.
- Иконки: Material Symbols Rounded как `val WIcons.X: ImageVector` в `ui/icon/`, по одной на файл, скачивать генератором (ссылка в `WIcons.kt`; ответ сжат gzip — `curl … | gunzip`, затем поменять package, имя на `WIcons.X` и `_x` на `_X`).
- Жидкое стекло (`ui/glass`, порт SimpMusic, GPL-3): источник `layerBackdrop` всегда сосед стекла, не родитель (иначе петля рендера). Без API 33 стекло рисует плоский вариант (`GlassSupported`).

## Эмулятор
- AVD `Medium_Phone_API_37.0`: `~/Android/Sdk/emulator/emulator -avd Medium_Phone_API_37.0 -no-boot-anim` в фоне, готовность: `adb shell getprop sys.boot_completed` = 1.
- Пакет debug-сборки `dev.wahha.wtube.debug`, запуск `adb shell am start -n dev.wahha.wtube.debug/dev.wahha.wtube.MainActivity`.
- Проверка без скриншотов: `adb shell uiautomator dump` и тексты из XML; скриншот (`adb exec-out screencap -p`) уменьшать перед просмотром.
- Воспроизведение: `adb shell dumpsys media_session | grep -m1 'state=PlaybackState'` (PLAYING и растущая позиция). Открыть видео: `adb shell "am start -a android.intent.action.VIEW -d 'https://youtu.be/<id>' -p dev.wahha.wtube.debug"`.
- После `connectedDebugAndroidTest` эмулятор может остаться в горизонтальной ориентации: `adb shell settings put system user_rotation 0` (автоповорот выключен).
- Двойной тап и мультитач через `adb input` не воспроизвести (каждый вызов — отдельный процесс, слишком медленно): двойной тап проверять в `AppTest` (`doubleClick`), щипок — только на телефоне. Долгое нажатие в тесте — через `advanceEventTime`, а не `Thread.sleep`.
- Если сверху висит чёрный прямоугольник — это релизная `dev.wahha.wtube` в «картинке в картинке»: `adb shell am force-stop dev.wahha.wtube`.
- Особенности эмулятора: Gboard при первом вводе показывает окно про стилус (закрыть «Cancel»); VP9-декодер тянет до 720p60, выше качества скрыты как неподдерживаемые; `c2.goldfish.h264.decoder` даёт цветные полосы на вертикальных трансляциях.

## Референсы
- `projects/_refs/`: SimpMusic (логин, InnerTube), LibreTube (NewPipeExtractor из Kotlin), NewPipe (плеер), NewPipeExtractor. Только читать.
- Прежде чем повторять механику из референса, проследить её целиком, а не один класс.
