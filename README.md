# CDKer

[![License](https://img.shields.io/badge/license-MIT-blue.svg)](LICENSE)
[![Java](https://img.shields.io/badge/Java-17%2B-red.svg)](https://adoptium.net/)

CDKer 是一个运行在Spigot1.18+的Minecraft服务器插件，用于管理和分发兑换码（CDK）。它允许服务器管理员创建可兑换的代码，玩家可以使用这些代码获得奖励，如物品、金钱或其他游戏内福利。

## 目录

- [功能特性](#功能特性)
- [安装说明](#安装说明)
- [配置说明](#配置说明)
- [使用教程](#使用教程)
  - [创建CDK](#创建cdk)
  - [使用CDK](#使用cdk)
  - [管理CDK](#管理cdk)
- [HTTP 管理接口](#http-管理接口)
- [权限节点](#权限节点)
- [数据库支持](#数据库支持)
- [命令参考](#命令参考)
- [构建项目](#构建项目)
- [贡献](#贡献)
- [许可证](#许可证)

## 功能特性

- 🎁 **创建多种类型的CDK**：支持创建一次性使用或可多次使用的兑换码
- 📦 **绑定命令奖励**：每个CDK可以绑定多个命令，如给予物品、金钱等
- ⏰ **设置过期时间**：可以为CDK设置过期时间，过期后无法使用
- 🔐 **权限控制**：区分玩家与管理员权限，确保安全操作
- 🌍 **多语言支持**：支持中文和英文界面
- 💾 **数据持久化**：支持SQLite和MySQL数据库，确保数据安全
- 📤 **导入导出功能**：可以将CDK数据导出为YAML文件或从YAML文件导入
- 📋 **列表分页**：支持分页浏览CDK列表，便于管理大量CDK
- 📢 **使用广播**：可配置CDK使用时的全服广播通知
- 🔄 **热重载配置**：支持在不重启服务器的情况下重载配置文件
- 🌐 **HTTP 管理接口**：可选的 Bearer 鉴权 REST API，支持创建/销毁/查询 CDK，依赖按需下载

## 安装说明

1. 下载最新版本的插件JAR文件
2. 将JAR文件放入服务器的 `plugins` 文件夹中
3. 启动或重启服务器
4. 插件会自动生成配置文件，位于 `plugins/CDKer/` 目录下
5. 根据需要修改配置文件
6. 使用 `/cdk reload` 命令重新加载配置

## 配置说明

插件的主要配置文件位于 `plugins/CDKer/config.yml`：

```yaml
# CDK配置
cdk:
  # CDK字符集
  charset: "ABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789"
  # CDK长度
  length: 12
  # 默认兑换次数
  default-uses: 1
  # 语言配置 (支持: zh_CN, en_US, ja_JP)
  language: "zh_CN"
  # 消息前缀
  prefix: "&bCDKer &7> &f"
  # 数据库配置
  database:
    type: "sqlite" # sqlite 或 mysql
    sqlite:
      file: "cdk.db"
    mysql:
      host: "localhost"
      port: 3306
      database: "cdk"
      username: "root"
      password: "password"
      table-prefix: "cdk_"

# 插件基础设置
settings:
  # 是否在使用CDK时广播
  broadcast: false
  # 广播消息模板 (支持 {player} 和 {type} 变量)
  broadcast-message: "§e玩家 {player} 使用了一个 {type} CDK!"

# 权限相关配置
permissions:
  # 管理员权限节点
  admin: "cdk.admin"
  # 使用CDK权限节点
  use: "cdk.use"
  # 创建CDK权限节点
  create: "cdk.create"
  # 查询CDK权限节点
  query: "cdk.query"
```

## 使用教程

### 创建CDK

创建CDK的基本语法：
```
/cdk create <数量> "<命令1|命令2|...>" [次数] [备注] [过期时间] [类型] [允许多次使用]
```

示例：
```
/cdk create 5 "give {player} diamond 1|say 恭喜获得钻石" 1 "新手礼包" "2025-12-31 23:59" "newbie" true
```

参数说明：
- `<数量>`: 要生成的CDK数量 (1-100)
- `<命令>`: 玩家兑换时执行的命令，多个命令用 `|` 分隔
- `[次数]`: 每个CDK可被兑换的总次数，默认为配置文件中的默认兑换次数
- `[备注]`: CDK的备注信息
- `[过期时间]`: 格式为 `yyyy-MM-dd HH:mm`，默认为 "forever"
- `[类型]`: 自定义类型标识
- `[允许多次使用]`: true/false，是否允许同一玩家多次兑换

### sleep 等待控制

在命令序列中可以使用 `sleep <时长>` 在多条命令之间插入延迟，常用于"临时给予"等场景（例如先发放道具，等待一段时间后收回）。

- 时长可为纯数字（单位：秒），或带单位 `s`（秒）、`m`（分）、`h`（小时），如 `30`、`30s`、`5m`、`1h`，最大 30 天；`create`/`set` 时就会校验语法，写错会直接提示并拒绝。
- `sleep` 通过服务器调度器实现，不会阻塞主线程；等待到几点几分由服务器时间决定，服务器卡顿不影响计时。
- 等待期间玩家掉线或服务器重启都不会丢：剩余命令和到期时间一起存进数据库，玩家再次上线后自动接着执行（全程无提示）。
- 示例（临时给予钻石 60 秒）：
  ```
  /cdk create 1 "give {player} diamond 1|sleep 60|clear {player} diamond 1" 1 "临时钻石"
  ```

### 使用CDK

玩家可以使用以下命令兑换CDK：
```
/cdk use <兑换码>
```

### 管理CDK

#### 查询CDK信息
```
/cdk query <id/cdk> <标识符>
```

#### 列出所有CDK
```
/cdk list [页码] [类型]
```

#### 删除CDK
```
/cdk del <id/cdk> <标识符>
```

#### 设置CDK属性
```
/cdk set <id/cdk> <标识符> <属性> <值>
```

可设置的属性包括：
- `remaining_uses`: 剩余使用次数
- `commands`: 命令列表
- `expire_time`: 过期时间
- `note`: 备注
- `cdk_type`: CDK类型
- `per_player_multiple`: 是否允许多次使用

#### 增加CDK使用次数
```
/cdk add <id/cdk> <标识符> <数量>
```

#### 导入CDK
```
/cdk import <文件名> [replace|append]
```
> 其中replace表示覆盖，append表示追加

#### 导出CDK
```
/cdk export <文件名>
```

## HTTP 管理接口

仿造 FakePlayer-CE 的可选 HTTP 管理接口，默认关闭，适合 Web 面板和自动化脚本调用。

### 启用与依赖自动下载

在 `config.yml` 中设置：

```yaml
http-admin:
  enabled: true
  host: "127.0.0.1"
  port: 3254
  token: "自定义令牌"
  allow-get: true
  interface:
    create: true
    delete: true
    query: true
    list: true
    set: true
    add: true
    logs: true
    reload: true
    export: true
    import: false
    import-replace: false
    delete-all: false
```

Undertow 等运行库**不打包进插件 jar**：首次以 `enabled: true` 启动时会在**后台线程**下载到 `plugins/CDKer/libs/`，下载完成并校验通过后才启动 HTTP 服务，**不会阻塞开服**；之后复用缓存。每个 jar 都会与内置的 SHA-256 摘要逐字节比对，缓存文件每次启动也会重新校验，校验失败即重新下载，绝不加载未经验证的 jar。仓库地址**只允许 https**（杜绝明文下载被劫持）。

也可以用启动参数指定 Maven 镜像（必须为 https，兼容 FakePlayer-CE 的参数名，`CDKer.` 前缀优先）：

```bash
java -DLeaf.library-download-repo=https://maven.aliyun.com/repository/public -jar paper.jar
java -DCDKer.library-download-repo=https://repo1.maven.org/maven2 -jar paper.jar
```

HTTP 相关配置同样支持用启动参数覆盖（优先级高于 `config.yml`），例如：

```bash
java -DCDKer.http-admin.enabled=true \
     -DCDKer.http-admin.host=127.0.0.1 \
     -DCDKer.http-admin.port=3254 \
     -DCDKer.http-admin.token=my-secret \
     -jar paper.jar
```

支持的参数键：`enabled`、`host`、`port`、`token`、`allow-get`、`allowed-hosts`（逗号分隔）、`cors.enabled`、`cors.allowed-origins`、`cors.max-age`、`rate-limit.requests-per-minute`、`rate-limit.auth-failures`、`rate-limit.lockout-seconds`。

### 调用方式

- `GET` 与 `POST` 均支持（`allow-get: false` 时只允许 `POST`）；参数放在 query string 中。
- 令牌**只能**通过请求头传递：`Authorization: Bearer <token>`。
- 响应为 JSON，格式为 `{"status":"success", ...}` 或 `{"status":"failure","msg":"..."}`。
- 每个接口都可在 `http-admin.interface` 下单独开关；`/cdk/delete-all` 默认关闭。

### 端点

| 端点 | 说明 | 主要参数 |
|------|------|----------|
| `/health` | 健康检查 | 无 |
| `/cdk/create`（别名 `/create`） | 创建 CDK | `amount`、`commands`（`\|` 分隔，支持 `sleep`）、`uses`、`note`、`expire`、`type`、`multi` |
| `/cdk/delete`（别名 `/cdk/destroy`、`/delete`、`/destroy`） | 销毁 CDK（同时清理使用日志） | `id` 或 `code` |
| `/cdk/query`（别名 `/query`） | 查询 CDK 详情 | `id` 或 `code` |
| `/cdk/list`（别名 `/list`） | 分页列出 CDK | `page`、`per-page`、`type` |
| `/cdk/set`（别名 `/set`） | 修改属性 | `id`/`code`、`property`、`value` |
| `/cdk/add`（别名 `/add`） | 增加兑换次数 | `id`/`code`、`amount` |
| `/cdk/logs`（别名 `/logs`） | 分页查询兑换日志 | `page`、`per-page`、`player`/`uuid`/`type` |
| `/cdk/reload`（别名 `/reload`） | 重载配置与语言文件 | 无 |
| `/cdk/export`（别名 `/export`） | 导出 CDK 到插件目录内的 YAML 文件；出于安全禁止使用 `config.yml`、`lang_*.yml`、数据库文件等名称 | `file`（默认 `cdks.yml`） |
| `/cdk/import`（别名 `/import`） | 从插件目录内的 YAML 文件导入（默认关闭）；同样禁止读取插件配置/数据库文件 | `file`、`replace` |
| `/cdk/delete-all`（别名 `/delete-all`） | 清空全部 CDK 与日志（默认关闭） | 无 |

示例：

```bash
# 创建 2 个 CDK，每个可兑换 1 次
curl -G 'http://127.0.0.1:3254/cdk/create' \
  -H 'Authorization: Bearer my-secret' \
  --data-urlencode 'amount=2' \
  --data-urlencode 'commands=give {player} diamond 1|say 感谢兑换' \
  --data-urlencode 'uses=1' \
  --data-urlencode 'note=新手礼包' \
  --data-urlencode 'type=newbie'

# 销毁指定 CDK
curl -G 'http://127.0.0.1:3254/cdk/delete' \
  -H 'Authorization: Bearer my-secret' \
  --data-urlencode 'code=ABCDEFGHIJKL'
```

安全说明：

- 接口没有 TLS，请勿直接暴露到公网；优先绑定 `127.0.0.1` 并使用反向代理与防火墙限制访问。
- **反向代理注意事项**：经反代后服务端看到的来源 IP 都是代理的地址，按 IP 的限流/失败锁定会按“代理这一个 IP”计算——任何人连续输错 `auth-failures` 次令牌都会让该 IP（也就是所有经代理的请求）被锁定 `lockout-seconds` 秒。建议在反代层自行做鉴权与限流，或调高阈值；如需按真实客户端区分，请在可信代理后正确传递并信任 `X-Forwarded-For`（本插件默认不信任该头，以免被伪造绕过）。
- 内置 Bearer 鉴权、Host/Origin 白名单、CORS、按 IP 限流与失败锁定；追踪客户端数量达到上限后会拒绝新客户端。内部异常只写日志，对外统一返回 `Internal server error`，不泄露 SQL 或文件路径。
- `import` / `import-replace` / `delete-all` 三个高危接口在代码与配置中均**默认关闭**（即使旧配置文件缺少对应键也不会被意外打开），需要时请显式设为 `true`。
- 修改 `host`/`port`/`token` 后需要重启服务器才生效；其他配置项可通过 `/cdk/reload` 热重载。

## 权限节点

- `cdk.admin`: 管理员权限，可以执行所有命令
- `cdk.use`: 使用CDK权限
- `cdk.create`: 创建CDK权限
- `cdk.query`: 查询CDK信息权限

## 数据库支持

CDKer支持两种数据库类型：

### SQLite（默认）
轻量级的文件数据库，适合小型服务器。

### MySQL
适合大型服务器，支持网络连接和更好的性能。

要使用MySQL，请在配置文件中修改数据库设置：
```yaml
cdk:
  database:
    type: "mysql"
    mysql:
      host: "your_mysql_host"
      port: 3306
      database: "your_database_name"
      username: "your_username"
      password: "your_password"
      table-prefix: "cdk_"
```

## 命令参考

| 命令 | 权限 | 说明 |
|------|------|------|
| `/cdk help` | 无 | 显示帮助信息 |
| `/cdk create <数量> "<命令>" [次数] [备注] [过期时间] [类型] [允许多次使用]` | cdk.create | 创建CDK |
| `/cdk use <兑换码>` | cdk.use | 使用CDK |
| `/cdk query <id/cdk> <标识符>` | cdk.query | 查询CDK信息 |
| `/cdk view <id/cdk> <标识符>` | cdk.query | 在控制台或非玩家环境中查看CDK详情（纯文本、不带 hover） |
| `/cdk del <id/cdk> <标识符>` | cdk.admin | 删除CDK |
| `/cdk list [页码] [类型]` | cdk.admin | 列出所有CDK |
| `/cdk log [页码]` | cdk.log | 列出玩家兑换记录，支持分页和筛选（/cdk log filter <player|uuid|type> <值> [页码]） |
|  |  |  注: 在客户端中，鼠标悬停玩家名会显示 UUID；悬停命令数会显示命令列表。使用 `/cdk log view <id>` 可查看单条记录详情（含完整命令列表）。 |
| `/cdk set <id/cdk> <标识符> <属性> <值>` | cdk.admin | 设置CDK属性 |
| `/cdk add <id/cdk> <标识符> <数量>` | cdk.admin | 增加CDK使用次数 |
| `/cdk reload` | cdk.admin | 重新加载配置 |
| `/cdk import <文件> [replace\|append]` | cdk.admin | 从文件导入CDK |
| `/cdk export <文件>` | cdk.admin | 导出CDK到文件 |

## 构建项目

要从源代码构建插件，您需要：

1. JDK 17 
2. Apache Maven 3.6 

构建步骤：
```bash
git clone https://github.com/baicaizhale/CDKer.git
cd CDKer
mvn clean package
```

构建后的JAR文件将位于 `target/` 目录中。

## 贡献

欢迎任何形式的贡献！如果您发现了bug或有改进建议，请提交[Issue](https://github.com/baicaizhale/CDKer/issues)或[Pull Request](https://github.com/baicaizhale/CDKer/pulls)。

## 第三方工具
- [MC-CDKer-Generator](https://github.com/EndlessPixel/MC-CDKer-Generator)：一个简单的 CDK 批量生成脚本，支持自定义物品池和权重，采用20位随机字符串作为cdk代码，目前仅支持give

## 许可证

本项目采用MIT许可证开源，详情请见 [LICENSE](LICENSE) 文件。
