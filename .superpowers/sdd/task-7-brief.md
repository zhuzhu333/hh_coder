### Task 7: 添加公开注册接口 /auth/register

**Files:**
- Modify: `bootstrap/src/main/java/com/hh/ai/user/controller/AuthController.java`

**Interfaces:**
- Consumes: `UserService`
- Produces: `POST /auth/register` 公开端点（位于 `/auth/**` 排除路径内，无需登录）
- 注意：AuthController 当前只注入了 `AuthService`，需改为注入 `UserService` 或同时注入了两者

- [ ] **Step 1: 在 AuthController 添加 register 方法**

File: `bootstrap/src/main/java/com/hh/ai/user/controller/AuthController.java`

在现有字段基础上新增:
```java
private final UserService userService;
```

然后 `@RequiredArgsConstructor` 会自动将构造函数更新。

新增方法:
```java
@PostMapping("/auth/register")
public Result<String> register(@RequestBody UserCreateRequest requestParam) {
    return Results.success(userService.create(requestParam));
}
```

`/auth/register` 在 `/auth/**` 路径下，已被 SaTokenConfig 排除，无需登录即可访问。

- [ ] **Step 2: 验证编译**

```bash
mvn compile -pl bootstrap -am
```
预期：BUILD SUCCESS

- [ ] **Step 3: Commit**

```bash
git add bootstrap/src/main/java/com/hh/ai/user/controller/AuthController.java
git commit -m "feat: 添加公开注册接口 /auth/register"
```

---

