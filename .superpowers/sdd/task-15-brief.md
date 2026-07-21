### Task 15: 端到端验证

- [ ] **Step 1: 启动后端**

```bash
mvn spring-boot:run -pl bootstrap
```
确认启动日志无报错，端口 9090 启动成功。

- [ ] **Step 2: 启动前端**

```bash
cd front && npm run dev
```
确认端口 3000 启动，Vite proxy 正常工作。

- [ ] **Step 3: 手动验证核心流程**

1. 浏览器打开 http://localhost:3000 → 应显示登录页
2. 点击"去注册" → 填写用户名密码 → 注册成功 → 跳回登录页
3. 登录 → 进入控制台（/console/models）
4. 右侧内容区默认显示模型配置页
5. 点击"+ 添加配置" → 填写模型信息 → 保存 → 卡片列表出现新配置
6. 点击"测试" → 显示连通性结果
7. 左侧导航切换到"AI 员工"/"聊天室" → 显示"即将上线"
8. 点击退出 → 清除 token → 回到登录页

- [ ] **Step 4: 最终 Commit**

```bash
git add -A
git commit -m "chore: 端到端验证通过"
```
