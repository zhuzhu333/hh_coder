# hh_coder 本地启动说明

本地环境已切换为：JDK 25 + Docker 内的 PostgreSQL 17 + Redis 7（数据库由 MySQL 迁移为 PostgreSQL）。

## 1. 环境要求

| 组件 | 位置 / 版本 |
| --- | --- |
| JDK | `D:\java\jdk`（Temurin 25.0.5.1） |
| Maven | `D:\tools\maven\apache-maven-3.9.16\bin\mvn.cmd` |
| Node.js | v24+ |
| Docker Desktop | 需先启动，WSL 引擎运行中 |

## 2. 启动数据库与 Redis

在项目根目录执行：

```powershell
docker compose up -d --wait
```

- PostgreSQL：`localhost:5432`，库 `hh_coder`，用户 `hh_coder`，密码 `hh_coder`
- Redis：`localhost:6379`，无密码，使用 database 19（容器已配置 32 个库）
- 首次启动空卷时会自动执行 `docker/postgres/init/01-schema.sql` 建表并写入 `admin/admin` 初始账号
- 重置数据：`docker compose down -v` 后再 `docker compose up -d --wait`

## 3. 启动后端

```powershell
$env:JAVA_HOME = 'D:\java\jdk'
$env:PATH = "D:\java\jdk\bin;D:\tools\maven\apache-maven-3.9.16\bin;$env:PATH"
mvn -DskipTests package
D:\java\jdk\bin\java.exe -jar bootstrap\target\bootstrap-1.0-SNAPSHOT.jar
```

后端地址：`http://127.0.0.1:9090/api/hh`

连接信息可通过环境变量覆盖：`DB_HOST` / `DB_PORT` / `DB_NAME` / `DB_USERNAME` / `DB_PASSWORD`、`REDIS_HOST` / `REDIS_PORT` / `REDIS_PASSWORD` / `REDIS_DATABASE`。

## 4. 启动前端

```powershell
cd front
npm install
npm run dev -- --host 127.0.0.1
```

访问 `http://127.0.0.1:3000/`，初始账号 `admin / admin`。

## 5. 说明

- JDK 23+ 默认关闭隐式注解处理，根 `pom.xml` 的 `maven-compiler-plugin` 已配置 `<proc>full</proc>` 以支持 Lombok。
- PostgreSQL 表使用 `jsonb` 存储 JSON 字段，JDBC URL 带 `stringtype=unspecified` 以兼容 MyBatis 直接写入字符串。
- MySQL 的 `ON UPDATE CURRENT_TIMESTAMP` 由 PostgreSQL 触发器 `set_update_time()` 等价实现。
- 原 `bootstrap/src/main/resources/sql/` 下的脚本均已改写为 PostgreSQL 语法，并按当前完整结构维护。
