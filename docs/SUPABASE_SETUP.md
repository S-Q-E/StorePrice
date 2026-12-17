# Настройка Supabase для StorePrice

Документ описывает этапы 4–7: создание проекта, применение SQL-миграций, настройку входа по номеру телефона и паролю, первого администратора, проверку RLS, включение Realtime, push-уведомления, CSV-импорт и администрирование сотрудников.

**Текущий статус (2026-12-17):** живой проект `zhqvrzowbvkeurikjatf` настроен. Миграции `001`–`006` применены, RLS/RPC/триггеры созданы, Phone provider включён, публичная регистрация отключена, первый администратор создан с подтверждённым телефоном и активным профилем. Вход по телефону/паролю и RLS с реальным JWT проверены API-запросами. Пользователь подтвердил на телефоне успешный вход, общий каталог, запись через RPC и офлайн-режим. Миграции `004` и `005` применены, Realtime-публикация проверена, push-уведомления доставляются на два телефона (Firebase-проект `spaceapp-c887e`, cron-задача `storeprice-send-price-notifications`). Миграция `202612170006_import_and_admin.sql` и Edge Function `admin-manage-employee` применены 2026-12-17; серверные сценарии этапа 7 проверены через API. Инструкции: `docs/PUSH_NOTIFICATIONS.md`, `docs/CSV_AND_ADMIN.md`.

## 1. Создание проекта

1. Создайте проект в [Supabase Dashboard](https://supabase.com/dashboard).
2. Запишите:
   - Project URL: `https://<project-ref>.supabase.co`;
   - публичный anon/publishable key;
   - project ref.
3. Публичный ключ можно использовать в Android-приложении. **Service Role key в APK, Git и документацию не попадает.**

## 2. Настройка Auth

### Телефон и пароль

1. Откройте **Authentication → Providers → Phone** и включите провайдер. В живом проекте он уже включён; при новой настройке до включения запрос `POST /auth/v1/token?grant_type=password` с телефоном возвращал `phone_provider_disabled`.
2. Отключите публичную самостоятельную регистрацию:
   - **Authentication → Settings → Allow new users to sign up** — в живом проекте выключено;
   - дополнительные переключатели регистрации по телефону — выключены.
3. Вход выполняется по номеру телефона и паролю. SMS-провайдер нужен для OTP/подтверждения номера через SMS. Если администратор создаёт пользователя с уже подтверждённым телефоном, SMS для входа не требуется; при запросе Dashboard можно оставить подтверждение по SMS выключенным.
4. Настройте срок жизни access token и refresh token в **Authentication → Sessions**. Клиент обязан обрабатывать истечение сессии и выполнять refresh.

После включения проверьте, что ложный вход возвращает уже не `phone_provider_disabled`, а `invalid_credentials`:

```bash
curl -sS -X POST "$SUPABASE_URL/auth/v1/token?grant_type=password" \
  -H "apikey: $SUPABASE_ANON_KEY" \
  -H "Content-Type: application/json" \
  -d '{"phone":"+77000000000","password":"not-a-real-password"}'
```

Публичная регистрация отключена, потому что новый профиль создаётся неактивным, а доступ к каталогу даёт только активированный профиль.

### Создание сотрудника

Начиная с этапа 7 администратор может создать сотрудника прямо в приложении: меню аккаунта → **Сотрудники и аудит** → **Добавить сотрудника**. Функция `admin-manage-employee` проверяет права, создаёт пользователя Auth с подтверждённым телефоном, а затем администратор нажимает **Активировать**. Ручной способ через Dashboard остаётся альтернативой:

В Dashboard: **Authentication → Users → Add user**:

- phone: `+7...`;
- password: надёжный пароль;
- auto confirm user: включено;
- user metadata: `{"display_name":"Имя сотрудника"}`.

Триггер `handle_new_user` создаст запись в `public.profiles` с ролью `employee` и `is_active = false`. Сотрудник сможет войти в Auth, но RLS не даст ему доступ к каталогу, пока администратор не активирует профиль.

Альтернатива для серверного скрипта — Supabase Admin API. Ключ `service_role` используется только на доверенном сервере и никогда не попадает в Android-модуль:

```bash
curl -X POST "$SUPABASE_URL/auth/v1/admin/users" \
  -H "apikey: $SUPABASE_SERVICE_ROLE_KEY" \
  -H "Authorization: Bearer $SUPABASE_SERVICE_ROLE_KEY" \
  -H "Content-Type: application/json" \
  -d '{
    "phone": "+77001234567",
    "password": "replace-with-strong-password",
    "phone_confirm": true,
    "user_metadata": {"display_name": "Имя сотрудника"}
  }'
```

## 3. Применение миграций

В живом проекте миграции `001` и `002` применены 2026-11-11. `public.profiles`, `products`, `price_history`, `device_tokens`, `audit_log` созданы, RLS включён. Для нового проекта файлы лежат в `supabase/migrations/` и применяются по порядку:

1. `202611100001_schema.sql` — таблицы, ограничения, индексы, вспомогательные функции и триггеры.
2. `202611100002_rls_and_rpc.sql` — RLS, права, серверные RPC для товаров и сотрудников.
3. `202611100003_hardening.sql` — оптимизация RLS через scalar subquery, отзыв прав у триггерных функций, RPC для FCM-токенов, единое сообщение о занятом штрихкоде, идемпотентный `create_product` с необязательным `p_id` и серверный запрет редактирования каталога для не-админов (`42501`).
4. `202611120004_realtime.sql` — идемпотентно добавляет `public.products` в publication `supabase_realtime`, чтобы Postgres Changes отправлял события каталога.
5. `202611130005_push_notifications.sql` — transactional outbox `notification_events`/`notification_deliveries`, триггер на `price_history` и worker RPC для Edge Function. Применена 2026-12-17 вместе с деплоем `send-price-notifications`.
6. `202612170006_import_and_admin.sql` — атомарный RPC `import_products` для CSV-импорта. Применена 2026-12-17; Edge Function `admin-manage-employee` задеплоена с проверкой JWT.

`003`–`006` идемпотентны, их можно запускать повторно. В живом проекте применены все миграции `001`–`006`. Android-клиент умеет работать и со старой четырёхаргументной версией `create_product`: при ошибке «function not found» он повторяет выгрузку legacy-товара без `p_id`. Идемпотентность этой выгрузки появляется после применения `003`.

### Вариант A. SQL Editor

1. Откройте **SQL Editor** в Supabase Dashboard.
2. Выполните содержимое `202611100001_schema.sql`.
3. Выполните содержимое `202611100002_rls_and_rpc.sql`.
4. Выполните содержимое `202611100003_hardening.sql`.
5. Выполните содержимое `202611120004_realtime.sql`.
6. Выполните содержимое `202611130005_push_notifications.sql` только после настройки Firebase и worker.
7. Выполните содержимое `202612170006_import_and_admin.sql` и задеплойте Edge Function `admin-manage-employee` по `docs/CSV_AND_ADMIN.md`.
8. Убедитесь, что ошибок нет. `001` и `002` рассчитаны на однократное применение; `003`–`006` идемпотентны и допускают повторный запуск.

### Вариант B. Supabase CLI

```bash
npm install -g supabase
supabase login
supabase link --project-ref <project-ref>
supabase db push
```

CLI применит файлы в лексикографическом порядке имён.

### Проверка применения

```sql
select tablename, rowsecurity
from pg_tables
where schemaname = 'public'
order by tablename;

select tablename, policyname, cmd
from pg_policies
where schemaname = 'public'
order by tablename, policyname;

select indexname, indexdef
from pg_indexes
where schemaname = 'public'
  and tablename = 'products';
```

Ожидаемые таблицы после `001`–`004`: `profiles`, `products`, `price_history`, `device_tokens`, `audit_log`. После `005` добавятся `notification_events` и `notification_deliveries`. У всех должна быть включена RLS (`rowsecurity = true`); таблицы уведомлений доступны только `service_role`.

После `003` дополнительно проверьте, что политики используют scalar subquery, а триггерные функции закрыты:

```sql
select policyname, qual, with_check
from pg_policies
where schemaname = 'public'
  and policyname in (
    'profiles_select_self_or_active',
    'profiles_update_own_display_name',
    'products_select_active',
    'price_history_select_active',
    'device_tokens_select_own',
    'device_tokens_insert_own',
    'device_tokens_update_own',
    'device_tokens_delete_own',
    'audit_log_select_admin'
  );

select has_function_privilege(
    'authenticated',
    'public.handle_new_user()',
    'execute'
); -- false

select has_function_privilege(
    'authenticated',
    'public.register_device_token(text, text)',
    'execute'
); -- true

-- после применения 005: worker RPC не должны быть доступны клиенту
select has_function_privilege(
    'authenticated',
    'public.claim_notification_events(integer)',
    'execute'
); -- false
select has_function_privilege(
    'service_role',
    'public.claim_notification_events(integer)',
    'execute'
); -- true
```

Публикация после применения `004` уже проверена 2026-11-12: `public.products` входит в `supabase_realtime`, флаги insert/update/delete включены, RLS на `products` включена. Для нового проекта или повторной проверки выполните:

```sql
select pubname, schemaname, tablename
from pg_publication_tables
where pubname = 'supabase_realtime'
  and schemaname = 'public'
  and tablename = 'products';
-- ожидается одна строка

select pubname, pubinsert, pubupdate, pubdelete, pubtruncate
from pg_publication
where pubname = 'supabase_realtime';
-- ожидается true для insert/update/delete
```

В Supabase Dashboard также можно проверить **Database → Replication → supabase_realtime**: таблица `products` должна быть включена. RLS остаётся обязательной: Realtime отправляет строки только тем подписчикам, которым `products_select_active` разрешает чтение. Клиент не применяет payload напрямую — любое событие запускает повторное чтение каталога через PostgREST и RLS.

## 4. Первый администратор

Первый администратор создан 2026-11-11 через Auth Admin API: телефон подтверждён, профиль переведён в `role = admin`, `is_active = true`. Клиент не может назначить себе роль.

Для нового проекта:

1. Создайте пользователя по телефону и паролю, как описано выше.
2. Возьмите `id` пользователя из ответа Admin API или Dashboard и выполните:

```sql
update public.profiles
set role = 'admin',
    is_active = true
where id = '<uuid-пользователя>';

select p.id, u.phone, p.display_name, p.role, p.is_active
from public.profiles p
join auth.users u on u.id = p.id
where p.id = '<uuid-пользователя>';
```

Важно: Supabase Auth хранит телефон без ведущего `+` (например, `77001234567`), хотя клиент входит с `+77001234567`. Поэтому обновлять профиль по `id` надёжнее, чем по строке телефона.

3. Войдите в приложение этим телефоном и паролем. Если профиль не активирован, RLS вернёт отказ.

### Активация сотрудника

```sql
update public.profiles p
set is_active = true
from auth.users u
where p.id = u.id
  and u.phone = '77007654321';
```

После появления административного экрана те же действия будут доступны через RPC `admin_set_employee_active` и `admin_set_employee_role`. Обе функции проверяют активного администратора на сервере и запрещают менять собственную роль/деактивировать себя.

## 5. Как устроена защита

| Объект | Чтение | Запись |
|---|---|---|
| `profiles` | активный сотрудник видит профили; неактивный — только свой | своё `display_name`; роль и активность — только через административные RPC |
| `products` | активный сотрудник, включая логически удалённые для будущей синхронизации | только RPC `create_product`, `update_product`, `soft_delete_product`, `restore_product` |
| `price_history` | активный сотрудник | только серверный триггер; строки неизменяемы |
| `device_tokens` | только свои записи | только свои записи |
| `audit_log` | только администратор | только серверные функции/триггеры |

Дополнительно:

- анонимная роль не имеет прав на таблицы;
- уникальность штрихкода — частичный уникальный индекс по `lower(barcode)` среди неудалённых товаров;
- `version` увеличивается триггером, а RPC проверяет ожидаемую версию и возвращает конфликт `40001`;
- история цены пишется атомарно в том же `UPDATE`, отдельного клиентского INSERT нет;
- создание, изменение, удаление и восстановление товара пишутся в `audit_log`;
- FCM-токены регистрируются через `register_device_token`, чтобы при смене пользователя на общем телефоне оставалась одна активная запись; `unregister_device_token` отключает устройство;
- пароли хранятся и проверяются Supabase Auth, не приложением.

## 6. Проверка RLS вручную

В SQL Editor можно временно переключить роль и claims. Все изменения откатываются.

```sql
begin;
set local role authenticated;
set local request.jwt.claim.sub = '<uuid-сотрудника>';
set local request.jwt.claim.role = 'authenticated';
set local request.jwt.claims = '{"sub":"<uuid-сотрудника>","role":"authenticated"}';

select count(*) from public.products;
select count(*) from public.audit_log;  -- для employee должно быть 0
rollback;
```

Для анонимного доступа:

```sql
begin;
set local role anon;
select count(*) from public.products;  -- ожидается отказ в доступе
rollback;
```

Проверка записи через RPC:

```sql
begin;
set local role authenticated;
set local request.jwt.claim.sub = '<uuid-администратора>';
set local request.jwt.claim.role = 'authenticated';

select * from public.create_product('Тестовый товар', 100, '1234567890123', 'doc-test');
select * from public.audit_log order by created_at desc limit 1;
rollback;
```

`create_product` должен вернуть строку, а `audit_log` — запись с действием `create`. После `rollback` тестовые данные исчезнут.

### Результат проверки живого проекта (2026-11-11)

- созданы 5 таблиц, 9 политик RLS, 8 функций и 5 триггеров;
- вход администратора по телефону/паролю через публичный publishable key → `200`, access token получен;
- `GET /rest/v1/products` и `GET /rest/v1/profiles` с реальным JWT → `200`;
- `GET /rest/v1/profiles` без JWT → `401`;
- `GET /auth/v1/settings` → `external.phone: true`, `disable_signup: true`.

Пользователь подтвердил на телефоне вход, общий каталог, запись через RPC и офлайн-режим. Ещё не проверены через живой JWT: деактивация сотрудника, смена роли, неизменяемость истории цен и принудительный refresh токена.

## 7. Конфигурация Android

Публичные параметры читаются из локального файла, исключённого из Git. Ожидаемые ключи:

```properties
SUPABASE_URL=https://<project-ref>.supabase.co
SUPABASE_ANON_KEY=<publishable-key>
```

`SUPABASE_URL` должен быть базовым адресом проекта, без `/rest/v1/`. Сборка дополнительно убирает завершающий `/` и `/rest/v1`, но правильнее хранить базовый URL. Параметры попадают в `BuildConfig` только как публичные значения.

Не добавляйте в `local.properties`, `BuildConfig`, APK или Git:

- `SUPABASE_SERVICE_ROLE_KEY` / secret key;
- Personal Access Token Supabase;
- пароли сотрудников;
- Firebase service account;
- приватные ключи.

Для одноразовой настройки живого проекта используется локальный `supabase_admin.env` с PAT, secret key и данными администратора. Он добавлен в `.gitignore` и не должен попадать в репозиторий. После настройки его лучше перенести в менеджер секретов или удалить.

Реализовано в Android:

- `supabase-kt` 3.0.0, `auth-kt`, `postgrest-kt`, `realtime-kt`, Ktor OkHttp;
- экран входа по номеру телефона и паролю с валидацией и русскими сообщениями;
- нормализация телефона к E.164 (`8 700...`, `+7 700...`, 10 цифр);
- восстановление сессии, refresh, выход;
- проверка `public.profiles.is_active` после входа и при обновлении сессии;
- неактивный или отсутствующий профиль разлогинивает пользователя;
- access/refresh token хранятся в приватных `SharedPreferences`; пароль не сохраняется;
- `android:allowBackup="false"` и запрет cloud backup/device transfer, чтобы токены не копировались;
- выход доступен из меню аккаунта в каталоге;
- начальная синхронизация `products` в Room keyset-пагинацией по 1000 строк, включая мягко удалённые записи;
- инкрементальная синхронизация по курсору `updated_at`; полный снимок повторяется только при отсутствии курсора или пустой локальной таблице;
- курсор и время последней успешной синхронизации хранятся в приватном `SharedPreferences`, схема Room не менялась;
- создание, изменение и удаление через `create_product`, `update_product`, `soft_delete_product`; после ответа RPC строка кэшируется в Room;
- передача `version` из Room и отдельное сообщение при конфликте версий;
- одноразовая выгрузка legacy-товаров из Room при первом входе; локальный UUID передаётся как `p_id`, поэтому повтор не создаёт дубликат; активный серверный штрихкод имеет приоритет;
- Realtime-подписка на `products` при активном приложении; событие запускает инкрементальную синхронизацию, а не применяет payload напрямую;
- автоматическая синхронизация при восстановлении сети и после возврата в foreground;
- индикатор сети, время последней успешной синхронизации, состояние «Обновление…» и кнопка ручного обновления;
- при ошибке сети Room сохраняет последний снимок, а при `isOffline` кнопки изменения скрыты.

Сессия хранится в обычных приватных `SharedPreferences`, без отдельного шифрования. Это не секрет уровня `service_role`, но для повышенных требований можно заменить `SessionManager` на EncryptedSharedPreferences/Keystore.

Room остаётся источником данных для UI и поиска; Supabase обновляет Room, а записи идут через RPC. `004_realtime.sql` применена, publication проверена; живая доставка событий на двух устройствах ещё не проверена. WorkManager, фоновая синхронизация и очередь офлайн-записей пока не реализованы; конфликты версий обрабатываются серверным `version` и сообщением в форме.

## 7.1. Push-уведомления

Полная инструкция: `docs/PUSH_NOTIFICATIONS.md`. Кратко:

1. Создать Firebase-проект, добавить Android-приложение `com.storeprice.app`, положить `google-services.json` в `app/` (файл игнорируется Git).
2. Создать service account Firebase Admin и сохранить JSON только в Supabase Secrets как `FIREBASE_SERVICE_ACCOUNT_JSON`.
3. Задать `NOTIFICATION_WORKER_SECRET`; задеплоить `send-price-notifications` с `--no-verify-jwt`.
4. Применить `005`, затем настроить `pg_cron`/внешний планировщик для POST с `x-worker-secret`.
5. Проверить `notification_events` и `notification_deliveries`, push на двух устройствах и отсутствие уведомления на устройстве автора.

Секреты Firebase и `service_role` не попадают в APK, `local.properties` или Git. FCM-токены не являются средством авторизации.

## 8. Чек-лист безопасности перед подключением клиента

- [x] Публичная регистрация отключена (`disable_signup: true`).
- [x] Первый администратор создан, телефон подтверждён, профиль активен.
- [x] Все таблицы имеют RLS; `products`, `profiles`, `price_history`, `device_tokens`, `audit_log` этапа 4 и `notification_events`/`notification_deliveries` после `005`.
- [x] `anon` не имеет прав на таблицы (анонимное чтение `profiles` → `401`).
- [x] Новый пользователь получает `is_active = false` — проверено 2026-12-17 через Edge Function `admin-manage-employee`: созданный профиль `employee`, `is_active = false`.
- [ ] Проверено, что деактивированный сотрудник не читает каталог и не вызывает RPC (на устройстве остаётся проверить).
- [ ] Проверено, что сотрудник не может изменить себе роль (живой API-тест ещё не выполнялся отдельно).
- [ ] Проверено, что история цен не редактируется и не удаляется (локально проверено, через живой JWT — нет).
- [x] Проверено, что `service_role`/secret key и PAT отсутствуют в APK, Git и `local.properties`; сканирование APK `0.7.0` и Git 2026-12-17 подтвердило отсутствие секретов.
- [ ] Проверено, что прямой INSERT/UPDATE товара из клиента запрещён, запись идёт через RPC (права таблиц проверены, отдельный живой тест не выполнялся).

## 9. Ограничения текущего этапа

- Живой проект Supabase настроен: миграции `001`–`006` применены; Phone provider включён, публичная регистрация отключена, первый администратор создан. `003_hardening.sql` применена 2026-11-13, проверка роли `42501` активна на сервере; Edge Functions `send-price-notifications` и `admin-manage-employee` задеплоены, cron работает.
- Вход администратора и чтение `products`/`profiles` через RLS проверены API-запросами; анонимный доступ к `profiles` получает `401`.
- Пользователь подтвердил на телефоне успешный вход, общий каталог, запись через RPC и офлайн-режим. Через живой API 2026-12-17 проверены активность/роль сотрудника, отказы `42501`, импорт CSV, создание/сброс пароля и аудит; принудительный refresh после истечения токена ещё не проверен.
- Создан тестовый сотрудник с ролью `employee`; конфликт версий между двумя устройствами через живой JWT не проверен.
- Realtime и инкрементальная синхронизация реализованы в Android; `004_realtime.sql` применена и publication проверена, живая доставка событий на двух устройствах ещё не проверена.
- Firebase-проект `spaceapp-c887e` подключён (`google-services.json` локально, service account в секрете Supabase), миграция `005` применена, `send-price-notifications` задеплоена, cron работает; пользователь подтвердил доставку push на два телефона.
- Номер телефона может быть переиспользован оператором связи. Поэтому сотрудников деактивируют, а не удаляют; аккаунты создаёт только администратор.
