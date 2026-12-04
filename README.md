# Java Server Log Viewer

Linux 서버에서 실행 중인 Java 서버(Tomcat, JEUS, Spring 앱 등)의 로그 파일을 웹 브라우저에서 **안전하게 실시간(SSE)** 으로 보는 WAR 애플리케이션입니다.

```
Browser ─ JSP/JS ─ Spring MVC Controller ─ Service ─ LogFileStreamManager ─ Linux log file (Java NIO)
```

* Spring MVC 5.3 + Servlet 3.1 + JSP/JSTL, **Spring Boot / SPA 미사용**, DB 불필요
* Java 8 바이트코드(`--release 8`), Java 11/17/21 WAS에서도 동작 (Spring 5.3 = `javax.servlet`)
* 로그 읽기는 `FileChannel`(NIO)만 사용. **`tail`, `Runtime.exec`, `ProcessBuilder` 미사용**, 파일 쓰기는 등록 정보 JSON 한 개(`RegistryStore`)뿐 (테스트가 소스를 검사해 강제)

## 빌드

```bash
mvn clean package          # 테스트 포함, target/log-viewer.war 생성
mvn clean package -DskipTests
```

## 빠른 실행 (개발용, Jetty)

```bash
# Linux / macOS / Git Bash
mvn jetty:run -Dlog.viewer.env=dev -Dlog.viewer.config=/path/to/lv.properties
```

```powershell
# Windows PowerShell: -D 인자는 반드시 따옴표로 감싸야 합니다 (점(.)에서 인자가 쪼개짐)
mvn jetty:run "-Dlog.viewer.env=dev" "-Dlog.viewer.config=C:\path\to\lv.properties"
```

접속: http://localhost:8080/log-viewer/

`dev` 프로파일은 `log.auth.mode=anonymous-dev`(인증 해제)이므로 **개발 PC에서만** 사용하세요.

## Tomcat 배포

1. `target/log-viewer.war` → `$CATALINA_BASE/webapps/log-viewer.war`
2. 외부 설정 파일 지정 (`$CATALINA_BASE/bin/setenv.sh`):
   ```bash
   CATALINA_OPTS="$CATALINA_OPTS -Dlog.viewer.env=prod -Dlog.viewer.config=/etc/log-viewer/log-viewer.properties"
   ```
3. 인증 설정: `WEB-INF/web.xml`의 `security-constraint`/`login-config` 주석을 해제하고 `conf/tomcat-users.xml`에 `logviewer` 역할 사용자 추가 (또는 아래 "인증 연동").
4. Tomcat 8.5 / 9 (Servlet 3.1+, async 지원). Tomcat 10+ 는 `jakarta.*` 이므로 Spring 6 으로의 마이그레이션이 필요합니다.
5. Nginx/Apache 앞단 사용 시 SSE 버퍼링을 꺼야 합니다 (`proxy_buffering off; proxy_read_timeout 1h;`).

## JEUS 배포 시 주의사항

* JEUS 8 이상(Servlet 3.1) 필요. WAR 를 콘솔 또는 `jeusadmin deploy` 로 배포합니다.
* **Async 지원**: DispatcherServlet 과 필터는 코드(`WebAppInitializer`)에서 `asyncSupported=true` 로 등록됩니다. `web.xml` 의 metadata-complete 를 `true` 로 바꾸지 마세요(Servlet 3 초기화 비활성화됨).
* 클래스로더 충돌 시 `WEB-INF/jeus-web-dd.xml` 에서 `<enable-jsp-class-reloading>`/`<class-loader><prefer-web-inf-classes>true</prefer-web-inf-classes>` 로 WAR 내부 Spring/Jackson/SLF4J/Logback 을 우선 사용하도록 설정합니다.
* 인증은 JEUS 보안 도메인 + `<security-constraint>` 를 사용하거나 `UserResolver` 를 교체합니다.
* 시스템 프로퍼티는 JEUS 서버 JVM 옵션(`-Dlog.viewer.config=...`)으로 전달합니다.
* 방화벽/로드밸런서의 idle timeout 이 짧으면 SSE 가 끊깁니다(15초 heartbeat 전송, 브라우저는 자동 재연결).

## 설정 (`log-viewer.properties`)

우선순위(뒤가 우선): classpath `log-viewer.properties` → `log-viewer-<env>.properties`(`-Dlog.viewer.env=dev|test|prod`) → 외부 파일(`-Dlog.viewer.config=`) → JVM `-Dlog.*`. 값 안의 `${user.home}` 은 치환됩니다.

| 키 | 기본값 | 설명 |
|---|---|---|
| `log.enabled` | true | 전체 on/off |
| `log.home.enabled` | true | WAS 실행 사용자의 Home 하위 허용 |
| `log.allowed.paths` | (없음) | 추가 허용 Base 디렉터리(쉼표 구분) |
| `log.auth.mode` | container | `container` / `anonymous-dev`(개발 전용) |
| `log.auth.roles` | (없음) | 지정 시 해당 role 보유자만 접근 |
| `log.initial.lines` | 200 | 처음 표시할 최근 줄 수 (최대 `log.max.initial.lines`=2000) |
| `log.max.line.length` | 10000 | 한 줄 최대 길이(초과분 잘림) |
| `log.max.events.per.second` | 20 | 창(연결)당 초당 SSE 이벤트 수 |
| `log.max.lines.per.event` | 500 | 이벤트당 최대 줄 수 |
| `log.buffer.size` / `log.buffer.max.chars` | 5000 / 500000 | 연결당 큐 한도. 초과 시 **오래된 줄 폐기** + "N줄 건너뜀" 알림 |
| `log.max.connections.per.user` | 10 | 사용자당 동시 SSE |
| `log.max.total.connections` | 100 | 전체 동시 SSE |
| `log.max.open.files` | 100 | 동시에 열리는 파일 수 |
| `log.poll.interval.ms` | 500 | 파일 폴링 주기 |
| `log.sse.timeout.ms` | 1800000 | SSE 타임아웃(0=없음). 브라우저가 자동 재연결 |
| `log.show.path` | true | 선택 창에 파일 경로 표시 |
| `log.admin.roles` | logviewer-admin | 브라우저에서 로그 경로를 등록/삭제할 수 있는 role |
| `log.registry.enabled` | true | 브라우저 등록 기능 on/off |
| `log.registry.file` | `${user.home}/.log-viewer/registry.json` | 등록 정보 저장 파일(비우면 메모리) |

### 로그 등록 (서버 측 목록)

브라우저는 **ID 만** 전송하며 임의 경로 입력 기능은 없습니다.

```properties
# 단일 파일
log.entry.catalina.name=catalina.out
log.entry.catalina.path=/home/was/tomcat/logs/catalina.out
log.entry.catalina.group=Tomcat
log.entry.catalina.description=Tomcat console

# 디렉터리(패턴에 맞는 일반 파일 전부, 하위 디렉터리 제외)
log.entry.app1.type=dir
log.entry.app1.path=/home/was/app1/logs
log.entry.app1.pattern=*.log,*.out
log.entry.app1.group=Application
log.entry.app1.app=APP1
```

`group`/`app` 은 화면 분류용 라벨일 뿐이며 WAS 자동 탐지는 하지 않습니다.

### 브라우저에서 로그 경로 관리 (관리자 전용)

관리자는 상단 **[로그 경로 관리]** 버튼으로 로그 파일/디렉터리를 화면에서 등록·삭제할 수 있습니다.

* **누가**: `log.admin.roles`(기본 `logviewer-admin`) role 보유자만. 일반 사용자에게는 버튼이 보이지 않고 API 도 403 입니다. (`anonymous-dev` 모드에서는 모두 관리자)
* **무엇을**: 종류(파일/디렉터리), 경로, (디렉터리) 파일 패턴, 이름/분류/애플리케이션/설명. 경로는 직접 입력하지만 **서버가 `SecurePathResolver` 로 똑같이 검증**합니다. 허용 범위 밖, `..`, symlink 탈출, 시스템 경로, 숨김 경로(`.ssh` 등), 존재하지 않거나 읽을 수 없는 경로는 등록 자체가 거부되고 아무것도 저장되지 않습니다. 등록 후에도 **요청마다 재검증**하므로 나중에 symlink 로 바뀌어도 열리지 않습니다.
* **어디에 저장**: `log.registry.file`(기본 `${user.home}/.log-viewer/registry.json`)에 JSON 으로 저장되어 재시작 후에도 유지됩니다. 값을 비우면 메모리에만 저장, `log.registry.enabled=false` 면 기능 전체가 꺼집니다. 이 파일은 애플리케이션이 쓰는 **유일한 파일**이며(경로/라벨 메타데이터만, 로그 내용 아님) 로그 파일은 계속 읽기 전용입니다. 파일이 깨져 있으면 `.corrupt` 로 보존하고 빈 상태로 시작합니다.
* **properties 항목과의 관계**: 설정 파일의 `log.entry.*` 는 화면에서 삭제/수정할 수 없고(읽기 전용 표시), 화면 등록 항목의 id 는 `ui-` 로 시작합니다(properties 의 id 로는 사용 불가).
* **CSRF**: 등록/삭제 요청은 `X-Requested-With: LogViewer` 헤더가 없으면 거부됩니다(교차 사이트 폼/스크립트 차단).
* **감사 로그**: 등록/삭제는 서버 로그에 `AUDIT ... user=... path=...` 로 남습니다.

> 운영 시 Tomcat `tomcat-users.xml` 등에 `logviewer-admin` role 을 관리자에게만 부여하세요. 다른 인증 체계는 `UserResolver#isAdmin` 을 구현하면 됩니다.

## 보안 설정 설명

**허용 경로 = (WAS 사용자 Home 하위) OR (`log.allowed.paths` 하위)**

`SecurePathResolver` 가 모든 요청(및 rotation 후 재오픈)마다 다음을 수행합니다.

1. 절대경로 + `..` 세그먼트/NUL 문자 거부
2. `toRealPath()` 로 **symlink 해석 후** 실제 경로 획득 (없으면 404)
3. 일반 파일 + 읽기 가능 여부 확인
4. 실제 경로가 허용 Base(역시 real path)의 하위인지 `Path.startsWith` 로 비교 (문자열 비교 아님 → `/home/user2` 가 `/home/user` 로 오인되지 않음)
5. `/proc /sys /dev /etc /root /boot /run` 은 Base 를 잘못 설정해도 항상 거부, `/` 는 Base 로 무시
5-1. Base 아래 경로에 **`.` 으로 시작하는 폴더/파일**(`~/.ssh`, `~/.aws`, `.bash_history` 등)이 있으면 Home 하위여도 거부 (`app.log.1` 처럼 이름 중간의 점은 허용)
6. 디렉터리 항목은 파일명에 `/ \ : ..` 포함 금지 + 패턴 일치 필요

결과: `/etc/passwd`, `../../etc/passwd`, `/home/user/a/../../../etc/passwd`, `logs/link.log -> /etc/passwd`, 타 사용자 Home, `/var/log/messages` 는 모두 차단됩니다.

그 밖의 방어:

* **XSS**: 로그는 JSON 문자열로 전송하고 브라우저에서 `textContent` 로만 출력(`innerHTML` 미사용, 테스트가 강제). CSP(`script-src 'self'`, 인라인 스크립트 금지), `X-Content-Type-Options`, `X-Frame-Options` 헤더.
* **에러 노출 차단**: 사용자에게는 "로그 파일에 접근할 수 없습니다." 같은 고정 메시지만, 상세는 서버 로그에만 기록.
* **읽기 전용**: 파일 삭제/수정/생성/다운로드/명령 실행 기능 없음.
* **메모리 상한**: 연결당 큐 한도, 폴링당 최대 읽기 바이트, 최대 줄 길이, 초기 tail 스캔 한도.

### 인증 연동

* 기본 `ContainerUserResolver`: `request.getUserPrincipal()` 사용 → 컨테이너 인증/Spring Security/대부분의 SSO 에이전트와 호환. 미인증은 401.
* 다른 방식은 `UserResolver` 구현체를 만들고 `WebMvcConfig#userResolver` 빈을 교체합니다.
* 권한 확장: `LogAccessPolicy` 를 구현하면 `User → Role → Allowed Directory → Log File` 정책으로 확장할 수 있습니다(현재 `CommonAllowedPathPolicy`: 공통 정책).

## Linux 로그 파일 권한 설정

뷰어는 **WAS 프로세스 사용자 권한**으로 파일을 읽습니다. root 로 실행하지 마세요.

```bash
# 방법 1) 같은 사용자(예: was)로 앱과 WAS 를 실행 → Home 하위 로그는 추가 설정 없음
# 방법 2) 그룹 읽기 권한 부여
sudo groupadd logreaders
sudo usermod -aG logreaders was                 # WAS 사용자
sudo chgrp -R logreaders /opt/company/apps/logs
sudo chmod -R g+rX /opt/company/apps/logs      # 디렉터리 x, 파일 r
# 방법 3) ACL
sudo setfacl -R -m u:was:rX /opt/company/apps/logs
sudo setfacl -R -d -m u:was:rX /opt/company/apps/logs   # 새 파일에도 적용
```

그리고 `log.allowed.paths=/opt/company/apps/logs` 로 등록합니다. `/var/log` 등 시스템 로그는 의도적으로 노출하지 않습니다.

**logrotate**: `create`(rename 후 새 파일) 와 `copytruncate`(복사 후 truncate) 모두 처리합니다 (rotation 은 inode 변경, truncate 는 크기 감소로 감지). 파일이 잠시 없어도 다시 생길 때까지 대기합니다. 읽기 권한이 없는 새 파일이 생기면 화면에 오류가 표시됩니다.

## 사용법

* 상단: `로그 추가`, `1/2/4분할`, `새로고침`
* 창별: `Pause`(서버 연결을 끊고, `Resume` 시 최신 tail 부터 재표시), `Clear`(화면만), `Bottom`, `Auto`(자동 스크롤; 위로 스크롤하면 자동 해제, 바닥에 닿으면 재개), `Max`, `Close`, 검색(일치 줄만 표시/강조), 우하단 모서리 드래그로 크기 조절
* 화면에는 창당 최대 5000줄만 유지합니다.

## 프로젝트 구조

```
config/      WebAppInitializer, WebMvcConfig, LogViewerProperties
controller/  LogController, GlobalExceptionHandler
service/     LogService(목록/ID 해석), LogStreamService(SSE+제한), LogAccessPolicy, ConnectionLimiter
security/    UserResolver, ContainerUserResolver, AuthInterceptor, SecurityHeadersFilter
stream/      LogFileStreamManager(파일당 watcher 1개 공유), LogFileWatcher, LogClient(bounded queue), LogTailReader
util/        SecurePathResolver, LineSanitizer
```

동일 파일을 여러 브라우저가 열어도 파일은 한 번만 읽고 클라이언트에 fan-out 합니다.

## 테스트

`mvn test` — 경로 보안(정상/traversal/symlink/권한), tail, append·truncate·rotation·삭제 후 재생성, 고속 로그 backpressure, 다중 클라이언트, 연결/파일 수 제한, 컨트롤러(401/404/403/429, 오류 메시지 비노출), exec/파일 변경 API·`innerHTML` 금지 검사.
symlink 테스트는 Windows(권한 없음)에서는 자동 skip 되며 Linux 에서 실행됩니다.

## 알려진 한계 / TODO

* 파일 변경 감지는 폴링입니다(NFS 에서도 안정적). `WatchService` 는 확장 포인트.
* 역할별 허용 디렉터리(`LogAccessPolicy`)는 인터페이스만 제공, 구현은 공통 정책.
* 서버 재시작 시 브라우저 EventSource 가 자동 재연결하며 최근 N줄로 화면이 갱신됩니다.
* Jakarta EE 10(Tomcat 10+)은 Spring 6 + `jakarta.servlet` 로 마이그레이션 필요.
