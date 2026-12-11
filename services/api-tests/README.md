# API-регрессия текущей реализации — практика 5

Java 21 / Maven / JUnit 5 / REST-assured / Hamcrest / Awaitility.
Этот модуль не является частью профиля `all` и не запускает контейнеры из JUnit.

Полный запуск из корня репозитория, включая отдельный Compose-стек, fault-фазы и очистку:

```bash
bash scripts/run-api-tests.sh
```

Нужны Java 21, Maven, Docker Compose 2.24.4+ и Bash. Порты 18080–18099 должны быть свободны
в соответствии с override-файлом. Скрипт не подключается к ранее созданному одноимённому Compose-проекту.

Параметры `--skip-build`, `--skip-faults` и `--repeats 1|2|3` соответствуют параметрам PowerShell-версии.

На уже поднятом обычном стеке:

```powershell
mvn -B -f services/pom.xml -Papi-tests verify
```

Адреса централизованы в `support/Api.java`, переопределяются через `-Dapi.<service>.url=...`.
Тег `fault` в обычном Maven-прогоне исключён: его фазы требуют состояния зависимостей, которое готовит скрипт.

Набор фиксирует **текущее поведение сервисов**, а не полное соответствие `docs/api-spec.md`.
Например, ответы Authorization содержат MTI `0100`, Switch-generated отказы — `0110`,
карты сериализуют срок как `YYYY-MM`, удалённые карты недоступны через GET,
а `createdAt` не участвует в сравнении повторов Logger. Известный HTTP 500 на PATCH `DELETED`
проверяется отдельно как текущее ошибочное поведение, а не как правильный контракт.
Проверки статусов, денежных эффектов, дедупликации и конкретных причин отказов сохранены.

В Windows без `pwsh`:

```powershell
$env:JAVA_HOME = 'C:\Users\igorn\.jdks\temurin-21.0.11'
$env:Path = "$env:JAVA_HOME\bin;$env:Path"
powershell.exe -NoProfile -ExecutionPolicy Bypass -File scripts/run-api-tests.ps1
```

Каждый запуск архивирует прежний `target/run-artifacts` в соседний каталог с датой;
новый каталог содержит только выполненные фазы. В каждой фазе сохраняются логи Compose.
После намеренного отказа скрипт ожидает восстановления healthchecks с конечным сроком,
не прерывая ожидание из-за временного `unhealthy` зависимого Gateway.

Полная матрица, ограничения, история расхождений и порядок запуска — в
[`docs/practice-5/api-test-report.md`](../../docs/practice-5/api-test-report.md).
