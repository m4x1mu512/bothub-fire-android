# Android-приложение BotHub FiRe

Нативное Android-приложение на базе сайта **https://fire.bothub.ru/** (BotHub FiRe — «Finance Reinvented»): лента новостей и рынков показывается в WebView и обновляется в реальном времени, а нативный слой добавляет оповещения, графики, экспорт, офлайн-режим, виджет и синхронизацию между устройствами.

## Что умеет

| Возможность | Где реализовано |
|---|---|
| Живая лента сайта в WebView, котировки в реальном времени | `web/WebFragment.kt` |
| Офлайн-режим: сохранённые копии страниц + кэш котировок | `web/OfflineCache.kt`, Room |
| Push-уведомления о важных изменениях на рынке | `notify/Workers.kt` (локальные) + `notify/PushMessagingService.kt` (FCM) |
| Пользовательские оповещения при достижении ценовых уровней | `notify/AlertEvaluator.kt`, `ui/alerts/AlertDialogs.kt` |
| Вход через Google-аккаунт | `auth/AuthManager.kt` (Credential Manager → Firebase Auth) |
| Синхронизация оповещений и списка наблюдения между устройствами | `sync/SyncManager.kt` (Firebase Realtime Database) |
| Тёмная тема интерфейса (нативная + темы самого сайта) | `values-night/themes.xml`, `web/WebFragment.pushThemeToPage` |
| Виджет на главный экран | `widget/QuoteWidgetProvider.kt` |
| Экспорт данных в CSV и PDF | `export/CsvExporter.kt`, `export/PdfExporter.kt` |
| Графики в реальном времени (свечи, перекрестие) | `ui/charts/ChartView.kt`, `ui/charts/ChartRenderer.kt` |

## Источники данных

Приложение работает с публичными интерфейсами BotHub FiRe — ключи и регистрация не нужны:

- **REST** `https://fire.bothub.ru/api/…`
  - `/api/quotes?keys=CRYPTO:BTC,VIZ:GOLD&f=fx` — котировки;
  - `/api/trading/symbol?ref=CRYPTO:BTC` — описание инструмента и параметры запроса свечей;
  - `/api/chart/candles?market=crypto&symbol=BTC&tf=1d&n=400&lean=1[&before=…]` — свечи;
  - `/api/search?q=…` — поиск инструментов.
- **WebSocket** `wss://fire.bothub.ru/ws` — живая лента котировок (протокол `{"t":"sub",…}` → `{"t":"q",…}`), используется и в приложении, и на самом сайте.
- **MCP** `https://fire.bothub.chat/mcp` — read-only JSON-RPC: новости с оценкой важности (2..5), котировки, фундаментальные показатели. Лимит 60 запросов в минуту.

## Сборка

```bash
# JDK 17 и Android SDK 35 нужны локально
./gradlew :app:assembleDebug      # app/build/outputs/apk/debug/
./gradlew :app:assembleRelease    # app/build/outputs/apk/release/
```

Требования: Android Studio Ladybug+, JDK 17, Android SDK Platform 35, Build Tools 35.0.0. Минимальная версия устройства — Android 7.0 (API 24), целевая — 35.

## Настройка Firebase (по желанию)

Без Firebase приложение полностью работоспособно: лента, графики, офлайн, локальные оповещения и виджет работают. Firebase нужен для трёх вещей — входа через Google, push с сервера и синхронизации между устройствами.

1. Создайте проект в [Firebase Console](https://console.firebase.google.com/).
2. **Authentication → Sign-in method → Google**: включите, скопируйте *Web client ID*.
3. **Realtime Database**: создайте базу (production mode или с правилами, разрешающими доступ только владельцу):
   ```json
   { "rules": { "users": { "$uid": { ".read": "$uid", ".write": "$uid" } } } }
   ```
4. **Project settings → Service accounts**: сгенерируйте JSON-ключ для CI.
5. Скачайте `google-services.json` (или заполните ключи вручную) и укажите их в `local.properties`:
   ```properties
   FIREBASE_APP_ID=1:1234567890:android:abcdef
   FIREBASE_API_KEY=AIza…
   FIREBASE_PROJECT_ID=bothub-fire
   FIREBASE_SENDER_ID=1234567890
   FIREBASE_DATABASE_URL=https://bothub-fire-default-rtdb.firebaseio.com
   GOOGLE_CLIENT_ID=1234567890-abcdef.apps.googleusercontent.com
   ```
   Тот же набор ключей понимают переменные окружения — их использует CI.

Когда ключей нет, `FirebaseController` просто не поднимает Firebase: вход в приложении покажет подсказку, push не придёт, синхронизация выключена, остальное работает.

## Подпись релизной сборки

Положите `release.jks` в `keystore/` и опишите его в `local.properties`:
```properties
KEYSTORE_FILE=keystore/release.jks
KEYSTORE_PASSWORD=…
KEY_ALIAS=bothub
KEY_PASSWORD=…
```
Без этих полей release-сборка подписывается отладочным ключом — так пайплайн не падает до добавления секретов.

## GitHub Actions

Файл `.github/workflows/android.yml`:

- **push в `main`/`master`** — собираются `assembleDebug` и `assembleRelease`, APK попадают в артефакты прогона, создаётся GitHub-релиз с обоими файлами, и (если задан `FIREBASE_SERVICE_ACCOUNT`) APK публикуются в Firebase App Distribution;
- **pull request** — собирается только debug APK, чтобы проверить, что код собирается;
- **workflow_dispatch** — запуск вручную.

Секреты репозитория:

| Секрет | Назначение |
|---|---|
| `KEYSTORE_BASE64` | base64 содержимого `release.jks` |
| `KEYSTORE_FILE` | путь к ключу внутри репозитория (например `keystore/release.jks`) |
| `KEYSTORE_PASSWORD`, `KEY_ALIAS`, `KEY_PASSWORD` | параметры ключа |
| `FIREBASE_APP_ID`, `FIREBASE_API_KEY`, `FIREBASE_PROJECT_ID`, `FIREBASE_SENDER_ID`, `FIREBASE_DATABASE_URL` | конфигурация Firebase |
| `FIREBASE_SERVICE_ACCOUNT` | JSON сервисного аккаунта для публикации в App Distribution |
| `GOOGLE_CLIENT_ID` | Web client ID для входа через Google |

## Как это устроено

```
ru.bothub.fire
├── data/          модели, REST/MCP/WebSocket-клиенты, Room, репозитории
├── web/           WebView, мост FireBridge, офлайн-кэш страниц
├── notify/        каналы уведомлений, оценка алертов, воркеры, foreground-сервис, FCM
├── auth/          Google-вход через Credential Manager, инициализация Firebase
├── sync/          синхронизация оповещений и списка наблюдения
├── ui/            экраны: графики, оповещения, настройки
├── widget/        виджет на главный экран
└── export/        экспорт CSV и PDF
```

Данные в Room используются как офлайн-кэш: котировки, свечи, оповещения, список наблюдения, новости и снимки страниц. LiveFeed держит WebSocket-соединение и складывает подписки разных экранов (фоновый монитор и открытый график могут смотреть разные инструменты одновременно).

### Офлайн-режим

Каждая открытая страница сохраняется целиком (HTML) во внутреннее хранилище; при пропаже сети WebView показывает сохранённую копию, а котировки и графики берутся из Room. Статика (CSS/JS) остаётся в системном HTTP-кэше WebView.

### Оповещения

- **Ценовые уровни** — условия «выше/ниже уровня» и «изменение выше/ниже ±N %». Проверяются в реальном времени по живому фиду (foreground-сервис) и, как страховка, раз в 15 минут воркером.
- **Важные изменения** — новости с важностью выше порога (по умолчанию 4 из 5) из MCP-источника; дополнительно реагируем на резкое движение цены (порог настраивается).
- **Push с сервера** — Firebase Cloud Messaging: сервер может прислать сообщение о важном событии, оно показывается уведомлением.

### Тёмная тема

Нативная часть использует Material 3 DayNight; страница сайта переключается на её собственные тёмные темы (`aurora`, `city`, `bunker`) и светлые (`aurora-light`, `beach`, `excel`). Тема применяется сразу, без перезагрузки страницы.

## Ответственность

Материалы сервиса — не инвестиционная рекомендация. Приложение показывает данные BotHub FiRe и не даёт торговых рекомендаций.
