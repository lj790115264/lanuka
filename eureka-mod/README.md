# DevHelper — 开发辅助工具箱（注册中心 + 消息队列 + 任务调度 + 服务直调）

多模块开发辅助工具（首页 `/#/` 模块卡片，点击进入各模块）。

## 模块一：注册中心

基于官方 `spring-cloud-starter-netflix-eureka-server` 扩展：

- **100% 协议兼容 Spring Cloud**：注册 / 心跳 / 发现 / delta / 自我保护全部由官方 server 代码承载，Spring 应用按标准方式接入，零改动
- **手动录入服务地址**：把任意 IP:PORT（老系统、非 Java 服务、设备）注册成可被 Feign / LoadBalancer 按服务名发现调用的实例，永不剔除、重启自动恢复
- **内置管理控制台**：Vue 3 单页，实时查看实例、手动增删、任意实例状态覆盖（下线/恢复）
- **桌面壳（Tauri 2）**：双击即用，自动拉起 Java 服务并在窗口中打开管理页，关闭窗口自动结束服务进程

```
eureka-mod/
├── server/         Eureka 服务端 + 手动服务注入 + MQ/JOB/ES/CLI 模块 + Admin API（JDK 8, Boot 2.7.18, Cloud 2021.0.9）
├── admin-ui/       Vue 3 + Vite + TS + Element Plus 管理界面（构建产物进 server 静态资源）
├── sample-client/  验证用 Spring Cloud 应用（eureka-client + openfeign + rocketmq-client + xxl-job-core）
├── desktop/        Tauri 2 桌面壳（Java 作为子进程，端口就绪后导航到管理页）
└── scripts/        smoke.sh 协议冒烟测试
```



## 模块二：消息队列（RocketMQ 兼容内存 Broker）

内嵌的本地内存消息队列，**标准 `rocketmq-client` jar 直连收发**（remoting 协议，NameServer 9876 + Broker 10911），兼容 DefaultMQProducer / DefaultMQPushConsumer / rocketmq-spring-boot-starter / spring-cloud-stream-rocketmq。

```java
DefaultMQProducer producer = new DefaultMQProducer("demo-producer");
producer.setNamesrvAddr("localhost:9876");
producer.start();
producer.send(new Message("dev-demo-topic", "TAG", "hello".getBytes()));
```

- Topic 自动创建（每 Topic 8 读 8 写队列）、TAG 过滤、长轮询挂起唤醒
- 消费位点内存管理：不提交位点即重投（at-least-once）；支持 CONSUMER_SEND_MSG_BACK 重投到 `%RETRY%<group>`
- 纯内存：重启后 Topic/消息/位点清空；每队列最多保留 10000 条（自动丢最旧）
- 管理页 MQ 控制台（`#/mq`）：Topic 列表、队列位点、消费组积压、**手动发送消息**、消息查看、清空 Topic
- Admin API（前缀 `/admin/api/mq`）：`GET /status`、`GET /topics`、`POST /send`（手动发送）、`GET /messages?topic=&queueId=&limit=`、`GET /consumers`、`DELETE /topics/{topic}`
- 配置：`devhelper.mq.enabled`（默认 true）、`nameserver-port`、`broker-port`、`broker-name`、`max-messages-per-queue`

验证：sample-client 内置 `rocketmq-client:5.0.0` 真客户端（`/mq-demo/send`、`/mq-demo/received`、`/mq-demo/status`），端到端收发实测通过。


## 模块三：任务调度（XXL-Job 2.3.0 兼容手动调度中心）

内嵌的手动版 XXL-Job 调度中心，**官方 `xxl-job-core:2.3.0` 执行器 jar 直连注册**（协议 100% 兼容：/api/registry 心跳、/run 触发、/api/callback 回调、/log 日志、/kill 终止），不带定时 cron——所有执行都由控制台手动发起，适合联调时随时触发一次任务。

```java
// 应用侧零适配：官方 XxlJobSpringExecutor，admin 地址指向 DevHelper 即可
XxlJobSpringExecutor executor = new XxlJobSpringExecutor();
executor.setAdminAddresses("http://localhost:8761");
executor.setAppname("your-executor-app");
executor.setPort(9999);
```

- 执行器自动注册：30s 心跳，90s 无心跳自动判死；停机自动 registryRemove
- 控制台 JOB 页（`#/job`）：在线应用/地址、**带参数手动触发**（选择应用与地址、JobHandler 历史联想、阻塞策略、超时秒数）、触发记录（调度结果 + 执行回调结果）、执行日志滚动查看（2s 跟随）、运行中任务一键终止、单条重试
- jobId=logId：每次手动触发独立 JobThread，执行器侧空闲 ~90s 自动回收，无泄漏
- 纯内存：执行器列表/触发记录重启清空（保留最近 500 条触发记录）
- Admin API（前缀 `/admin/api/job`）：`GET /status`、`GET /apps`、`POST /trigger`、`GET /logs`、`POST /logs/{logId}/kill`、`GET /logs/{logId}/log-detail?fromLineNum=`
- 执行器协议面（`/api/registry`、`/api/registryRemove`、`/api/callback`）与官方调度中心等价，与主服务共用 8761 端口，兼容官方部署惯例的 `/xxl-job-admin` 路径前缀
- 配置：`devhelper.job.enabled`（默认 true）、`access-token`（与执行器 `xxl.job.accessToken` 一致，两侧均空则不校验）、`max-log-entries`、`http-timeout-ms`

验证：sample-client 内置官方 `xxl-job-core:2.3.0` 真执行器（appname `devhelper-demo`，端口 9999，含 `demoJobHandler` 参数回显 / `demoSlowJobHandler` 慢任务 / `demoFailJobHandler` 失败样例），注册、触发、回调、日志、终止全链路实测通过。

### Groovy 任务（两种执行通道）

触发任务时可选任务类型 **BEAN / Groovy 脚本（GLUE_GROOVY）**：

- **本地执行**（推荐）：脚本在 DevHelper 服务端进程内运行，**不需要任何执行器在线**。脚本绑定三个变量：
  - `cli` — 按服务名直调 Eureka 注册服务（见「模块五：服务直调 CLI」）：

    ```groovy
    def r = cli.get('USER-SERVICE', '/api/users/1')   // r.status / r.body / r.ok / r.json()
    cli.post('ORDER-SERVICE', '/order/cancel', '{"orderId":1}')
    cli.put(...)  cli.delete(...)  cli.apps()          // 列出全部注册应用与实例
    log('status=' + r.status)                          // 写入执行日志（println 同样入日志）
    ```

  - `params` — 任务参数字符串；`log(...)` — 滚动日志（控制台「日志」实时跟随）
  - 触发记录 appname 固定 `devhelper-local`、地址 `local`；kill/超时通过「停止标志 + 中断」生效（脚本每次调用 `cli` 前会检查停止标志；既不调 cli 又吞掉中断的死循环脚本只能重启服务终止——开发工具按此设计取舍）
- **远程执行器（GLUE 透传）**：脚本按官方 `GLUE_GROOVY` 协议透传给在线执行器，在执行器 JVM 内编译运行（xxl-job-core 2.3.0 自带 groovy）。源码为**继承 `IJobHandler` 的类**（2.3.0 新 API 无参 execute）。DevHelper 在分发前自动于**源码尾部注入 `DevCli` 助手类**（GLUE 协议无绑定机制，类注入是唯一通道；脚本自带 DevCli 同名类时跳过注入），脚本即可像本地模式一样按服务名直调注册服务：

  ```groovy
  import com.xxl.job.core.context.XxlJobHelper
  import com.xxl.job.core.handler.IJobHandler

  class DemoGlueJobHandler extends IJobHandler {
    @Override
    public void execute() throws Exception {
      def r = DevCli.get('USER-SERVICE', '/api/users/1')   // r.status / r.body / r.ok / r.instanceId / r.json()
      DevCli.post('ORDER-SERVICE', '/order/cancel', '{"orderId":1}')
      DevCli.put(...)  DevCli.delete(...)
      DevCli.request('X-SVC', 'POST', '/path', body, [Authorization: 'Bearer x'])
      DevCli.apps()                                        // 全部注册应用清单
      XxlJobHelper.log('status=' + r.status + ' body=' + r.body)
    }
  }
  ```

  注入的助手经 `devhelper.cli.public-url`（默认 `http://localhost:8761`，执行器跨主机时改 LAN 地址）回连 DevHelper 的 CLI **raw 透传模式**（目标的 status/body 原样返回，脚本端零 JSON 解析依赖）；配置 `devhelper.admin.token` 后助手自动携带该 token。安全提示：token 会随注入源码下发到执行器，且 GLUE 源码等同执行器进程内任意代码——仅用于自用联调环境

- 脚本历史：控制台自动保留最近 10 份源码（localStorage），可一键载入；单条「重试」对本地任务自动取回源码回填
- 安全提示：本地 Groovy 等同于在服务端进程内执行任意代码——这是本工具的设计用途（联调自用），请勿把 DevHelper 暴露给不受信任的网络；配置 `devhelper.admin.token` 后控制台请求需带 `X-Admin-Token`


## 模块四：ES 服务端（Elasticsearch 5.6 兼容本地服务端）

内嵌的本地 Elasticsearch 5.6 兼容服务端（HTTP 9200，Netty 实现 REST 子集），**官方 `elasticsearch-rest-high-level-client:5.6.1` jar 直连调试**，索引与文档持久化到 `{data-dir}/es/indices/*.json`，重启不丢；支持从 OceanBase（MySQL 协议）/ MySQL **手动全量同步**表数据到本地索引。

```java
// 应用侧零适配：官方 5.6.x HLRC，地址指向 DevHelper 即可
RestClient lowLevel = RestClient.builder(new HttpHost("127.0.0.1", 9200, "http")).build();
RestHighLevelClient client = new RestHighLevelClient(lowLevel);
client.index(new IndexRequest("order_v1", "order", "1")
        .source(mapOf("orderNo", "SO-1", "amount", 100)));
```

- 能力范围（对照 5.6.1 HLRC 实际 API 面）：`index / get / exists / update（doc 合并 + upsert）/ delete / bulk（NDJSON） / search / scroll / clearScroll / info / ping`；get、delete 对缺失文档按 ES 语义返回 404（客户端得到 found=false）
- 查询 DSL 子集：bool（must/should/must_not/filter + minimum_should_match）、term/terms、match、match_phrase、multi_match、range（新旧两种格式）、prefix、wildcard、exists、missing、ids、query_string（纯词）；sort、from/size、_source 过滤；聚合 terms/sum/avg/min/max/value_count/stats/cardinality（含 `typed_keys` 响应，5.6 客户端可直接解析）
- 索引管理：PUT/HEAD/DELETE /{index}、_mapping（存储不校验）、_settings、写文档自动建索引；`op_type=create`、`version_type=external` 冲突返回 409
- 版本语义：_version 递增；文档不存在时 get/exists 返回 not found、delete 返回 result=not_found（_version -3），与真实 5.6 一致
- **数据库全量同步**：控制台配置 OceanBase/MySQL 数据源 + 任务（自定义 SELECT、主键列作 _id、字段重命名映射、可选先清空目标索引），手动触发，500 行/批写入本地索引；数据源与任务配置持久化在 `{data-dir}/es/sync/config.json`。`jdbc:oceanbase:`（官方 oceanbase-client）与 `jdbc:mysql:`（mysql-connector-j）两种 URL 均可；**OceanBase Oracle 模式租户**请写 Oracle 语法 SELECT（如 `SELECT ... FROM DUAL`、大写列名可用字段映射转成小写字段），连通性探测用的 `SELECT 1 FROM DUAL` 对两种模式都兼容
- 控制台 ES 页（`#/es`）：索引列表/新建/删除、文档分页浏览与 JSON 增删改、DSL 调试框、同步数据源/任务/执行历史
- Admin API（前缀 `/admin/api/es`）：`GET /status`、索引/文档/搜索 CRUD、`/sync/datasources`（含 `/test`）、`/sync/tasks`（含 `/run`）、`/sync/runs`
- 协议面端口独立于 8761：`devhelper.es.http-port`（默认 9200），另有 `enabled`、`cluster-name`、`scroll-ttl-seconds`、`max-scroll-contexts`
- 明确不支持：transport 9300、真分词与相关性打分、高亮、别名、脚本（scripted update 返回 400）、嵌套聚合、DSL→SQL 中转直查

验证：sample-client 内置 `elasticsearch-rest-high-level-client:5.6.1` 真客户端（`com.lanuka.demo.EsSampleClient`，`mvn -pl sample-client compile exec:java -Dexec.mainClass=com.lanuka.demo.EsSampleClient`），ping/info/索引/版本冲突/读写/bulk/搜索/聚合/scroll/删除 35 项断言全过；重启 server 后索引与文档自动恢复。


## 模块五：服务直调 CLI（按服务名调用注册服务）

魔改 Eureka 直接暴露 CLI 接口：**POST /admin/api/cli/invoke** 指定服务名即可把任意 HTTP 请求转发到该服务的注册实例上——不需要知道实例 IP，也不需要接入 Feign/LoadBalancer，curl、Groovy 脚本、任何能发 HTTP 的东西都可用。

```bash
# 列出全部注册应用与实例
curl http://localhost:8761/admin/api/cli/apps

# 按服务名调用（app 自动转大写；UP 实例自动轮询）
curl -X POST http://localhost:8761/admin/api/cli/invoke \
  -H 'Content-Type: application/json' \
  -d '{"app":"USER-SERVICE","method":"GET","path":"/api/users/1"}'

# 指定实例 / 带 body 与请求头 / 指定超时
curl -X POST http://localhost:8761/admin/api/cli/invoke \
  -H 'Content-Type: application/json' \
  -d '{"app":"ORDER-SERVICE","instanceId":"ORDER-SERVICE:10.1.2.3:8080","method":"POST",
       "path":"/order/cancel","body":"{\"orderId\":1}",
       "headers":{"Authorization":"Bearer xxx"},"timeoutMs":5000}'
```

- 请求字段：`app`（必填，自动大写）、`path`（必填）、`method`（默认 GET，支持 GET/POST/PUT/DELETE/PATCH，PATCH 经 POST + `X-HTTP-Method-Override` 隧道）、`instanceId`（可省略，省略时 UP 实例轮询）、`body`（字符串，上限 1MB）、`headers`（透传，自动补 Content-Type）、`contentType`、`timeoutMs`（默认 `devhelper.cli.http-timeout-ms`=10000）
- 响应字段：`status`、`body`（响应体截断到 `devhelper.cli.max-response-bytes`=256KB 并置 `truncated`）、`instanceId`/`address`（实际命中的实例）、`durationMs`
- 错误约定：app 未注册或无 UP 实例 → 400；instanceId 不存在 → 404；目标连接失败 → 502；读超时 → 504（均 `{error}` 体）
- 与 JOB 模块联动：本地 Groovy 脚本的 `cli` 绑定即该接口的进程内封装（零 HTTP 开销）；远程 GLUE 脚本可经 HTTP 调本接口
- 控制台注册中心页：每个实例行有「直调」按钮，弹窗内选方法/路径/请求体直接调用并展示响应
- Admin API（前缀 `/admin/api/cli`）：`GET /apps`、`POST /invoke`（请求体可加 `"raw":true` 走透明代理模式：目标 status/content-type 原样返回、命中实例在响应头 `X-Devhelper-Instance`——远程 GLUE 注入的 DevCli 助手即走该模式）
- 配置：`devhelper.cli.enabled`（默认 true）、`http-timeout-ms`、`max-response-bytes`、`public-url`（远程 GLUE 注入助手回连地址）、`glue-helper-enabled`（是否注入 DevCli，默认 true）

验证：`scripts/smoke.sh` 内含 CLI 正/反例与本地 Groovy `cli` 直调断言；远程 GLUE 透传经 sample-client 官方执行器实测（脚本内调 CLI 接口回调 200）。


## 模块六：SFTP 服务端（本地内嵌 SFTP 服务器）

本地内嵌 SFTP 服务器（Apache MINA sshd）：**FileZilla / scp / 代码里的 JSch 直连本机传文件**，与 ES 模块同思路——本地起服务端给别人连。密码与公钥（authorized_keys）两种认证。

- **开箱即用**：初次启动默认 `sftp://devhelper@本机:2222`（账号 `devhelper` / 密码 `devhelper`），根目录 `{data-dir}/sftp/root`
- **运行时配置**：端口/账号/密码/根目录/authorized_keys 路径全部走控制台或 `PUT /admin/api/sftp/config`，持久化在 `{data-dir}/sftp/server.json`，**保存后自动重启监听**（无需重启 Java 进程）；密码接口不回显，留空 = 保持已存
- **公钥认证**：把客户端公钥（`id_*.pub` 内容，OpenSSH 格式一行一个）追加到 `{data-dir}/sftp/authorized_keys` 即可免密登录（用户名仍需匹配配置账号）
- **Host key 固化**：SSH 主机密钥存 `{data-dir}/sftp/hostkey.pem`，服务重启后客户端不会报 "host key changed"
- 控制台 SFTP 页（`#/sftp`）：**文件浏览 tab**（浏览 SFTP 根目录内容、双击进目录、下载/删除客户端上传的文件，路径逃逸防护）+ 服务配置 tab（连接地址一键复制、实时会话数、启停/重启、配置表单）
- Admin API（前缀 `/admin/api/sftp`）：`GET /status`（含 `started`/`port`/`liveSessions`/`hasPassword`）、`GET /config`、`PUT /config`（校验+落盘+热重启；`password` 留空=沿用）、`POST /start|stop|restart`、`GET /files?path=`（列根目录内容，目录优先排序）、`GET /files/download?path=`（流式下载）、`DELETE /files?path=`（删除文件/目录，递归 + 10000 条目上限）——文件端点均限定在根目录内，`..` 等逃逸路径返回 400
- 错误约定：配置非法（端口越界/空用户名）→ 400 `{error}`；`devhelper.sftp.enabled=false` → 503；启动失败（端口占用等）在 `status.error` 里报告
- 配置：`devhelper.sftp.enabled`（默认 true）——唯一 yml 项，其余均为运行时配置
- 安全提示：本地/可信局域网开发用；密码明文存 server.json；默认账号请自行修改；对外暴露请自担风险

验证：`server` 内置 JUnit 集成测试用真实 JSch 客户端打服务器：密码认证上传/下载/列目录/重命名 round-trip、错误密码拒绝、ECDSA 公钥（authorized_keys）免密认证、热改配置换端口换账号后新旧凭证行为、停止/启动生命周期、非法配置拒绝且不影响运行中的服务，6 项全过。


## 快速开始

```bash
# 1. 构建管理界面（产物输出到 server/src/main/resources/static/admin）
cd admin-ui && npm install --registry=https://registry.npmmirror.com && npm run build && cd ..

# 2. 打包服务端（JDK 8+, Maven 3.6+）
mvn package -DskipTests

# 3. 启动
java -jar server/target/devhelper-server.jar
# 浏览器打开 http://localhost:8761/admin/  即管理控制台
# Spring 应用接入地址: http://localhost:8761/eureka/
```

验证用示例客户端：

```bash
java -jar sample-client/target/sample-client.jar
# http://localhost:18090/services        发现到的服务列表
# http://localhost:18090/feign-ping      Feign 按服务名调用手动服务 echo-svc
# http://localhost:18090/call/ECHO-SVC   LoadBalancer 按名调用（服务名可变）
# xxl-job 演示执行器随启动自动注册到 DevHelper（appname=devhelper-demo，端口 9999）
#   在 JOB 控制台选择该应用，触发 demoJobHandler / demoSlowJobHandler / demoFailJobHandler
```

桌面壳：

```bash
cd desktop
npm install --registry=https://registry.npmmirror.com
npx tauri build            # 产物在 src-tauri/target/release/bundle/
# 或 npx tauri dev 本地调试
```

桌面程序行为：**关闭窗口只是隐藏到系统托盘，注册中心继续后台运行**；左键单击托盘图标或右键选「显示管理界面」重新打开窗口；只有托盘菜单的「退出（停止注册中心）」才会真正结束服务进程。重复双击 exe 会聚焦已运行的窗口（单实例）。

## Spring 应用接入（与接入原生 Eureka 完全一致）

```yaml
spring:
  application:
    name: your-app

eureka:
  client:
    serviceUrl:
      defaultZone: http://localhost:8761/eureka/
    registry-fetch-interval-seconds: 30      # 默认值，可不动
  instance:
    prefer-ip-address: true
    lease-renewal-interval-in-seconds: 30    # 心跳间隔
    lease-expiration-duration-in-seconds: 90 # 租约时长
```

- 服务端需要鉴权时：`defaultZone: http://user:pass@host:8761/eureka/`（客户端自动携带 Basic Auth）
- 已知部署差异：spring-boot 版部署的 REST 前缀是 `/eureka/apps`（Netflix war 部署的 `/eureka/v2/apps` 在此不可用；Spring 客户端不受影响）

## 手动添加服务

方式一：管理页面「新增手动服务」；方式二：REST API。

```bash
# 新增（appName 自动转大写；instanceId/vipAddress/hostName 可省略，见服务端默认值）
curl -X POST http://localhost:8761/admin/api/manual -H "Content-Type: application/json" -d '{
  "appName": "OLD-SYSTEM",
  "ipAddr": "10.0.0.5",
  "port": 8080,
  "metadata": { "zone": "office", "desc": "内网老系统" }
}'

# 全量实例（含真实客户端与手动实例，标注 manual 来源）
curl http://localhost:8761/admin/api/overview

# 手动实例改状态
curl -X PUT "http://localhost:8761/admin/api/manual/OLD-SYSTEM/OLD-SYSTEM:10.0.0.5:8080/status?value=DOWN"

# 删除
curl -X DELETE http://localhost:8761/admin/api/manual/OLD-SYSTEM/OLD-SYSTEM:10.0.0.5:8080

# 任意实例（含真实客户端）状态覆盖 / 恢复 —— 等价官方 dashboard 下线按钮
curl -X POST "http://localhost:8761/admin/api/instance/YOUR-APP/your-host:your-app:8080/status?value=OUT_OF_SERVICE"
curl -X DELETE "http://localhost:8761/admin/api/instance/YOUR-APP/your-host:your-app:8080/status?value=UP"
```

添加后，其它 Spring 应用即可按服务名发现并调用（vipAddress 默认为服务名小写）：

```java
@FeignClient(name = "old-system")   // 调用 http://10.0.0.5:8080
public interface OldSystemClient { ... }
```

## Admin API 一览（前缀 /admin/api）

| 方法 | 路径 | 说明 |
|---|---|---|
| GET | /overview | 服务器状态 + 全量实例（manual 标注来源） |
| GET | /manual | 手动服务定义列表 |
| POST | /manual | 新增手动服务（重复 instanceId → 409） |
| PUT | /manual/{app}/{id} | 编辑（IP/端口/元数据等，自动重新注册） |
| PUT | /manual/{app}/{id}/status?value= | 手动实例改状态 |
| DELETE | /manual/{app}/{id} | 删除手动服务 |
| POST | /instance/{app}/{id}/status?value= | 任意实例状态覆盖 |
| DELETE | /instance/{app}/{id}/status?value= | 删除状态覆盖（恢复） |
| GET | /cli/apps | 注册应用与实例清单（CLI） |
| POST | /cli/invoke | 按服务名转发 HTTP 请求到注册实例（CLI） |
| GET | /sftp/status | SFTP 服务端状态（started/port/账号/会话数） |
| GET | /sftp/config | 当前运行时配置（密码不回显） |
| PUT | /sftp/config | 改端口/账号/密码/根目录（校验+落盘+热重启） |
| POST | /sftp/start、/stop、/restart | 启停内嵌 SFTP 监听 |
| GET | /sftp/files?path= | 列 SFTP 根目录内容（目录优先，防路径逃逸） |
| GET | /sftp/files/download?path= | 从根目录下载文件（流式 + UTF-8 文件名） |
| DELETE | /sftp/files?path= | 删除文件/目录（递归，10000 条目上限） |

鉴权：配置 `devhelper.admin.token: <token>` 后所有请求需带 `X-Admin-Token: <token>` 头；缺省关闭。

## 服务端配置（application.yml）

```yaml
server:
  port: 8761
devhelper:
  # 手动服务快照目录。缺省 ~/.devhelper/data（与启动方式/工作目录无关，
  # 命令行、IDEA、桌面程序共用同一份数据）；需要隔离时再显式配置
  # data-dir: ~/.devhelper/data
  admin:
    token: ""               # 非空则启用 X-Admin-Token 鉴权
eureka:
  server:
    enable-self-preservation: true   # 见下方「自我保护说明」
    use-read-only-response-cache: false  # 注册变化即时可见（官方支持该项，客户端无感知）
```

### 自我保护说明（重要）

手动实例不发送心跳但仍计入续约阈值，因此**默认配置下服务器会长期处于自我保护模式**：
真实客户端下线后不会被自动剔除（管理页会显示「低于阈值」告警及其最后心跳时间，由人判断是否手动下线）。手动实例自身两种模式下都安全：租约 ~24.8 天 + 服务端每小时续约，永不被剔除。

若希望死掉的真实客户端 ~3 分钟内被自动剔除：

```yaml
eureka:
  server:
    enable-self-preservation: false
```

## 冒烟测试

```bash
bash scripts/smoke.sh    # Eureka 协议 + MQ + JOB（含本地 Groovy）+ CLI + ES + SFTP 服务端断言
```

## XXL-Job 执行器接入（与接入原生 xxl-job-admin 完全一致）

```yaml
xxl:
  job:
    admin:
      addresses: http://localhost:8761   # 指向 DevHelper（/xxl-job-admin 后缀兼容，两种写法都行）
    accessToken: ""                      # 与 devhelper.job.access-token 一致；两侧均空则不校验
    executor:
      appname: your-executor-app
      port: 9999
      logpath: /data/applogs/xxl-job
      logretentiondays: 7
```

- handler 照常写 `@XxlJob("name")`；调度中心无定时器，触发全部来自 JOB 控制台（handler 名不上报协议，控制台手输 + 历史联想）

## 实现要点（为什么兼容性是「免费」的）

- 手动实例通过 spring-cloud-netflix 的 `InstanceRegistry`（`PeerAwareInstanceRegistryImpl` 子类）注入，走与真实客户端完全相同的注册路径——delta 队列、`apps__hashcode`、响应缓存、事件发布全部原生正确
- 防剔除不靠 hack：`Lease` 构造器用 **int 乘法** 计算 `durationInSecs * 1000`，超过 2147483 秒会 int 溢出为负（立即过期）。手动实例取 int 安全上限 ~24.8 天，服务端每小时 `renew()` 续期（每次续期把过期时间推后一个租期），等效永久
- 客户端 404 心跳自动重注册、`STARTING→UP`、`host:app:port` 实例 ID 等行为均为官方语义，无需服务端适配
