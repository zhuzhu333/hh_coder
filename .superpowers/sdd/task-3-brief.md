### Task 3: 添加 AgentScope 依赖 + OkHttp 到 infer-ai

**Files:**
- Modify: `infer-ai/pom.xml`

**Interfaces:**
- Produces: `agentscope-harness`、`agentscope-extensions-model-openai`、`okhttp` 可用

- [ ] **Step 1: 在 infer-ai/pom.xml 添加依赖**

在 `<dependencies>` 中添加：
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

- [ ] **Step 2: 验证编译**

```bash
mvn compile -pl infer-ai -am
```
预期：BUILD SUCCESS

- [ ] **Step 3: Commit**

```bash
git add infer-ai/pom.xml
git commit -m "feat: 引入 AgentScope 和 OkHttp 依赖"
```

---

