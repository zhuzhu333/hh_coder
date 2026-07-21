### Task 2: MySQL 数据库迁移

**Files:**
- Modify: `infer-ai/pom.xml`
- Modify: `bootstrap/src/main/resources/application.yaml`

**Interfaces:**
- Produces: MySQL 数据源配置
- Note: 用户需自行提供 MySQL 连接信息（host、port、database、username、password）

- [ ] **Step 1: 在 infer-ai/pom.xml 添加 MySQL 驱动**

在 `<dependencies>` 中添加：
```xml
<dependency>
    <groupId>com.mysql</groupId>
    <artifactId>mysql-connector-j</artifactId>
</dependency>
```

- [ ] **Step 2: 修改 application.yaml 数据源配置**

将现有的 PostgreSQL 数据源配置：
```yaml
spring:
  datasource:
    driver-class-name: org.postgresql.Driver
    type: com.zaxxer.hikari.HikariDataSource
    username: postgres
    password: postgres
    url: jdbc:postgresql://127.0.0.1:7901/ragent?client_encoding=UTF8
```
改为 MySQL（请根据实际环境修改 host、port、database、username、password）：
```yaml
spring:
  datasource:
    driver-class-name: com.mysql.cj.jdbc.Driver
    type: com.zaxxer.hikari.HikariDataSource
    username: ceat
    password: Ceat@2019
    url: jdbc:mysql://jdbc:mysql://rm-bp12230qe301uh2riio.mysql.rds.aliyuncs.com:3306/hh_coder?useUnicode=true&characterEncoding=utf8mb4&serverTimezone=Asia/Shanghai
```

- [ ] **Step 3: 在 MySQL 中创建数据库**

```sql
CREATE DATABASE IF NOT EXISTS hh_coder DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;
```

- [ ] **Step 4: 验证数据库连接**

```bash
mvn compile -pl bootstrap -am
```
预期：BUILD SUCCESS（Spring 启动后 MyBatis Plus 会自动建表）

- [ ] **Step 5: Commit**

```bash
git add -A
git commit -m "feat: PostgreSQL 迁移至 MySQL"
```

---

