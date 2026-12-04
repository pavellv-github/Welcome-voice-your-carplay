# Подготовка раздачи обновлений в WSL

## Что запускается

Этот репозиторий содержит Android APK, не серверное приложение. В WSL подготовлена только раздача APK: Python HTTP-сервер слушает `127.0.0.1:8765`, systemd timer каждые 15 минут запускает получение последнего успешного артефакта `Android` из `main`. CI проверяет тесты и собирает неподписанный APK. Сервер подписывает его собственным ключом, проверяет сертификат, выкладывает в каталог версии и атомарно переключает `latest.json`. Затем проверяет метаданные и APK через локальный HTTP; при ошибке переключение отменяется. Базы и миграций нет. Каталоги `/var/lib/ai-igor` (все версии) и `/etc/ai-igor` (настройки и секреты) не заменяются при обновлениях. Процесс защищён файловой блокировкой.

HTTP намеренно доступен только на localhost. Клиент Android принимает только HTTPS с доверенным сертификатом; нужна отдельно выбранная приватная схема HTTPS между магнитолой и сервером, например Tailscale с совместимым доступом и сертификатом. Это ещё не настроено и не проверено. Сам LAN-адрес Windows не доступен через точку доступа iPhone автоматически. Никаких портов в интернет не открывать. Убедитесь, что приватный HTTPS proxy пробрасывает запросы без перенаправления на `http://127.0.0.1:8765`, и что магнитола ему доверяет.

## Проверки с Мака без изменений сервера

```sh
ssh -F ~/.ssh/config_pavellv_pc -t pavellv_pc wsl.exe -d Ubuntu
```

В Ubuntu:

```sh
cat /etc/os-release
ps -p 1 -o comm=
cat /etc/wsl.conf 2>/dev/null
command -v systemctl python3 java apksigner curl
systemctl is-system-running
ip -brief address
```

В Windows отдельно проверьте `wsl.exe --version`, `wsl.exe --list --verbose`, правила существующего firewall и доступность нужного сетевого маршрута. Systemd в WSL и автозапуск дистрибутива при старте Windows не предполагаются включёнными. Не включайте или не меняйте их до согласования.

## Что потребуется до первого деплоя

- Python 3, systemd в WSL, JDK и Android SDK Build Tools с `apksigner`; проверьте фактические версии и пути. Docker и Docker Desktop не требуются.
- Рабочий приватный HTTPS URL; он должен быть одинаковым в GitHub variable `UPDATE_URL` (полный URL до `/latest.json`) и в серверной переменной `PUBLIC_BASE_URL` (без завершающего `/latest.json`).
- В GitHub Actions variables задать `VERSION_CODE_BASE` — целое число, выбранное так, чтобы сумма с номером запуска была больше всех выпущенных versionCode. Не уменьшать базу. Повторный запуск workflow использует тот же versionCode. Значения variables не секреты.
- GitHub fine-grained token только на чтение Actions выбранного репозитория в файле на сервере. GitHub API требует авторизацию для скачивания Actions artifacts, даже если репозиторий открыт. Не сохраняйте токен в репозиторий или команды shell history.
- Постоянный Android keystore, его alias и два файла паролей на сервере с отдельной защищённой резервной копией. Получите SHA-256 сертификата командой `apksigner verify --print-certs` на подписанном APK. Сравните сертификат с установленным APK: несовместимая подпись требует ручного удаления старой установки и может привести к потере настроек. Секреты и ключ не отправляются в CI.

## Первый ручной деплой из Терминала на Mac

Ниже — команды для первого развёртывания. Они не устанавливают пакеты, не меняют Windows/WSL и не включают автозапуск или таймер. Прежде чем выполнять изменяющие команды, убедитесь, что системный пользователь `ai-igor` и пути `/etc/ai-igor`, `/var/lib/ai-igor`, `/opt/ai-igor` свободны. Скрипт откажется перезаписывать их. При частичном сбое он также остановится при повторном запуске: сначала изучите состояние, не удаляйте данные автоматически.

1. Запустите в обычном Терминале Mac из любого каталога:

```sh
cd '/Volumes/pl hard/Develop/Welcome-voice-your-carplay'
ssh -F ~/.ssh/config_pavellv_pc -t pavellv_pc wsl.exe -d Ubuntu -- sh -c 'cat /etc/os-release; ps -p 1 -o comm=; command -v python3 systemctl curl java apksigner || true; id ai-igor || true; ls -ld /etc/ai-igor /var/lib/ai-igor /opt/ai-igor 2>/dev/null || true'
```

Если PID 1 — не `systemd`, или отсутствуют Python, curl, Java либо `apksigner`, остановитесь: потребуются отдельное согласование и подготовка окружения. `apksigner` может находиться вне PATH; в этом случае найдите его реальный абсолютный путь и укажите в конфигурации. Не устанавливайте Docker Desktop.

2. Передайте подготовленные файлы в WSL и откройте сессию. Первая команда создаёт временный каталог, вторая записывает в него файлы. Никаких таймеров не устанавливается.

```sh
ssh -F ~/.ssh/config_pavellv_pc pavellv_pc wsl.exe -d Ubuntu -- mkdir -p /tmp/ai-igor-deploy
tar -C deploy -cf - update.py updates.env.example ai-igor-http.service ai-igor-update.service install-manual.sh | ssh -F ~/.ssh/config_pavellv_pc pavellv_pc wsl.exe -d Ubuntu -- tar -xf - -C /tmp/ai-igor-deploy
ssh -F ~/.ssh/config_pavellv_pc -t pavellv_pc wsl.exe -d Ubuntu
```

Далее команды вводятся в открывшейся Ubuntu-сессии того же Терминала. Проверьте файлы и, если вы согласны на создание пользователя и установку локальных файлов сервиса, выполните:

```sh
ls -l /tmp/ai-igor-deploy
cat /tmp/ai-igor-deploy/install-manual.sh
sudo sh /tmp/ai-igor-deploy/install-manual.sh
```

Скрипт создаёт системного пользователя, каталоги и два unit-файла, затем выполняет `systemctl daemon-reload`. Он не устанавливает пакеты и не запускает сервис. Убедитесь, что локальный порт свободен, прежде чем запускать сервис:

```sh
ss -ltn | grep ':8765 ' || true
```

3. На сервере подготовьте существующий keystore и файлы паролей и токена, как указано выше. Не копируйте приватный ключ SSH и не отправляйте секреты в чат. Эти команды в Ubuntu откроют bash и сохранят введённые значения без отображения и без записи в историю. Предполагается, что keystore уже доступен в WSL; новые ключи этим способом не создаются.

```sh
bash
sudo -v
read -r -p 'Путь к существующему release.jks в WSL: ' ai_keystore
sudo test ! -e /etc/ai-igor/release.jks && sudo install -o root -g ai-igor -m 0640 "$ai_keystore" /etc/ai-igor/release.jks
unset ai_keystore
```

Проверьте успешность `install` перед продолжением. Следующая команда останавливается, если любой из трёх файлов уже существует:

```sh
for ai_file in github-token keystore-password key-password; do
  if sudo test -e "/etc/ai-igor/$ai_file"; then echo "Уже существует: $ai_file"; break; fi
  read -r -s -p "Введите $ai_file: " ai_secret; printf '\n'
  if [ -z "$ai_secret" ]; then echo 'Пустое значение; остановка.'; unset ai_secret; break; fi
  printf '%s\n' "$ai_secret" | sudo sh -c 'umask 077; cat > "$1" && chown root:ai-igor "$1" && chmod 0640 "$1"' sh "/etc/ai-igor/$ai_file" || { unset ai_secret; break; }
  unset ai_secret
done
unset ai_file
```

Не продолжайте, если ввод или запись файла завершились ошибкой. Файлы должны находиться по путям из `/etc/ai-igor/updates.env`, принадлежать `root:ai-igor` и иметь режим `0640`. Отредактируйте конфигурацию:

```sh
sudo nano /etc/ai-igor/updates.env
```

Укажите реальный приватный `PUBLIC_BASE_URL`, абсолютный `APKSIGNER`, keystore, alias, пути к файлам паролей и токена, а также отпечаток сертификата. Пример с `replace-with-trusted-private-host` — только шаблон, использовать его для публикации нельзя. Если приватный HTTPS ещё не выбран, остановитесь на этом шаге: с фиктивным URL обновление магнитолы работать не будет.

4. Для получения реального кандидата изменения workflow должны быть опубликованы в `main`, заданы GitHub variables `UPDATE_URL` и `VERSION_CODE_BASE`, а соответствующий запуск Actions должен завершиться успешно. До этого updater не найдёт артефакт `unsigned-release-candidate`. Текущие локальные изменения сами по себе в GitHub не попадают.

5. Выполните один ручной деплой и проверьте локальную раздачу:

```sh
sudo systemctl start ai-igor-http.service
sudo systemctl start ai-igor-update.service
sudo systemctl status ai-igor-http.service ai-igor-update.service --no-pager
curl -fsS http://127.0.0.1:8765/latest.json
sudo journalctl -u ai-igor-update.service -n 100 --no-pager
systemctl is-enabled ai-igor-http.service || true
systemctl is-enabled ai-igor-update.timer || true
```

Последние две команды — только проверка, они ничего не включают. `ai-igor-update.service` является oneshot и после успешного выполнения может иметь состояние `inactive (dead)`. Его результат проверяйте в журнале. `latest.json` и APK должны также проверяться через выбранный приватный HTTPS с магнитолы. До настройки HTTPS успешный локальный HTTP health check не подтверждает доступ с устройства.

Таймер, включение постоянной службы, запуск Ubuntu при старте Windows и проверка после перезагрузки Windows остаются отдельным этапом. Сам WSL может остановиться после закрытия последней сессии, поэтому первый ручной запуск не гарантирует постоянной доступности.

## Автоматические обновления

После успешной проверки ручного выпуска установите `ai-igor-update.timer` в `/etc/systemd/system/`, выполните `sudo systemctl daemon-reload` и `sudo systemctl enable --now ai-igor-http.service ai-igor-update.timer`. При работающей Ubuntu таймер проверяет успешные сборки `main` каждые 15 минут; APK подписывается на сервере и публикуется только после проверки. Выполнение сборки в GitHub начинается при push, доставка на сервер происходит с задержкой до следующей проверки. Несколько проверок защищены блокировкой.

Автозапуск этих служб внутри systemd не запускает Ubuntu после перезагрузки Windows. Для работы без входа пользователя нужен отдельно настроенный и проверенный запуск WSL в Windows; не считайте автодеплой круглосуточным, пока он не проверен после перезагрузки.

## Эксплуатация

```sh
sudo systemctl status ai-igor-http.service ai-igor-update.timer --no-pager
sudo journalctl -u ai-igor-http.service -u ai-igor-update.service -n 100 --no-pager
sudo systemctl start ai-igor-update.service
# Ручной откат публикации и пауза автообновления:
sudo -u ai-igor sh -c 'set -a; . /etc/ai-igor/updates.env; exec python3 /opt/ai-igor/update.py rollback'
# Возобновить дальнейшие автоматические обновления:
sudo -u ai-igor sh -c 'set -a; . /etc/ai-igor/updates.env; exec python3 /opt/ai-igor/update.py resume'
```

Ручной откат возвращает старые метаданные и ставит обновления на паузу. Android не устанавливает старый versionCode поверх нового: это восстановление публикации сервера, а не автоматическое понижение версии магнитолы. После возврата сохранённая более новая версия остаётся в `previous.json`; повторное переключение возможно командой rollback. Не удаляйте хранимые версии до проверки, какие из них используются ссылками `latest.json` и `previous.json`.
