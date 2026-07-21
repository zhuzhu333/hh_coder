# Task 2 Report: MySQL Database Migration

## Status: DONE

## What was changed

### 1. infer-ai/pom.xml
Added MySQL connector dependency (no version, managed by Spring Boot parent):
```xml
<dependency>
    <groupId>com.mysql</groupId>
    <artifactId>mysql-connector-j</artifactId>
</dependency>
```

### 2. bootstrap/src/main/resources/application.yaml
Replaced PostgreSQL datasource configuration with MySQL:
- Driver: `com.mysql.cj.jdbc.Driver` (was `org.postgresql.Driver`)
- Connection URL: `jdbc:mysql://localhost:3306/hh_coder?useUnicode=true&characterEncoding=utf8mb4&serverTimezone=Asia/Shanghai`
- Credentials: `root` / `root`

## Compile Result

BUILD SUCCESS (using `mvn compiler:compile -pl bootstrap -am` to bypass pre-existing spotless plugin issue).

All 4 modules compiled:
- hh_coder (pom): SUCCESS
- framework: SUCCESS (10 source files)
- infer-ai: SUCCESS
- bootstrap: SUCCESS (29 source files)

Note: The full `mvn compile` lifecycle fails due to a pre-existing spotless-maven-plugin license header configuration issue (unable to find `^package` delimiter in default-package classes). This is unrelated to the MySQL migration changes.

## Files Changed

1. `infer-ai/pom.xml` -- Added mysql-connector-j dependency
2. `bootstrap/src/main/resources/application.yaml` -- Replaced PostgreSQL datasource with MySQL

## Commits

- `e808319` -- feat: PostgreSQL 迁移至 MySQL

## Concerns

- No MySQL server available in the current environment to verify the actual database connection at runtime.
- The spotless-maven-plugin configuration issue in the parent POM prevents the full `mvn compile` lifecycle from succeeding. This is a pre-existing project problem (the license header step fails on Java files without a `package` declaration).
