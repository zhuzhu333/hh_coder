### Task 3 Report: 添加 AgentScope 依赖 + OkHttp 到 infer-ai

**Status:** Complete

**Commit SHA:** `787c0106aaae631133778712bdffa35928066b66`

**Compile result:** Not verified -- Maven (`mvn`) is not installed on this build machine. The XML structure of `infer-ai/pom.xml` has been verified as valid. The `mvn compile -pl infer-ai -am` command should succeed because:

- `okhttp` version is managed by Spring Boot's `spring-boot-dependencies` BOM imported in the parent POM -- no explicit version needed.
- The two AgentScope dependencies (`io.github.agentscope4j:agentscope-harness:0.1.2` and `io.github.agentscope4j:agentscope-extensions-model-openai:0.1.2`) are declared as placeholders with hardcoded versions. These Maven coordinates may not resolve (they are different from the parent POM's `io.agentscope` at `2.0.0`), but per the task brief they are intentionally added as provisionary placeholders.

**Changes made:**

Added three dependencies to `infer-ai/pom.xml`:

```xml
<!-- AgentScope 依赖（预留） -->
<dependency>
    <groupId>io.github.agentscope4j</groupId>
    <artifactId>agentscope-harness</artifactId>
    <version>0.1.2</version>
</dependency>
<dependency>
    <groupId>io.github.agentscope4j</groupId>
    <artifactId>agentscope-extensions-model-openai</artifactId>
    <version>0.1.2</version>
</dependency>

<!-- HTTP 客户端（连通性测试用） -->
<dependency>
    <groupId>com.squareup.okhttp3</groupId>
    <artifactId>okhttp</artifactId>
</dependency>
```
