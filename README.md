# tablehub

按「科目 + 学号」检索 Excel/CSV 表格答案的轻量系统。老师上传表格、维护名册与学生授权；学生只查自己被授权学科的内容，拿不到别的表，也进不了后台。前后端打进一个 jar，一个端口、一台机器就能跑。

## 功能

- **表格库**：上传 xlsx/xls/csv，自动解析工作表与小表，可按学科归档
- **两种检索**：关键词检索（跨表、命中行列高亮）、模板检索（按 `题号：题干` 批量匹配答案）
- **名册与授权**：学号、姓名、学科；学生只能查授权学科，服务端收口
- **账号体系**：超级管理员 / 管理者 / 使用者三级；令牌鉴权、改密后旧令牌立即失效
- **学生登录**：`open`（学号免密，仅限本机）或 `password`（激活码设密后学号 + 密码）
- **运维能力**：H2 单文件库、备份脚本、日志按天滚动、单实例锁、登录限流与审计
- **响应式界面**：手机浏览器可用

## 技术栈

后端 Java 17 + Spring Boot 3（Spring MVC、Spring Data JPA、H2/MySQL）+ Apache POI；前端 Vue 3 + Vite；打包为单个可执行 jar（前端静态资源内置）。

## 快速开始

前置：JDK 17、Maven 3.9+、Node.js 18+。

```bash
git clone <your-repo-url> tablehub
cd tablehub/frontend && npm install && npm run build
cd ../backend && mvn -DskipTests package
cd .. && ./start-tablehub.ps1      # Windows PowerShell
```

打开 `http://127.0.0.1:8080/`。

首次启动会自动生成：

- `backend/data/.db-password`、`.auth-secret`：数据库口令与令牌密钥，随机生成，**不要提交**
- `backend/data/.admin-init`：管理者初始账号与随机口令，形如 `admin=xxxxxxxx`，登录后请立即改密并删除该文件

默认管理者账号由 `app.admin.seed-accounts` 决定（默认 `admin:管理员`），可用 `TABLEHUB_SEED_ADMINS` 覆盖；留空则不创建。

开发模式（前端热更新）：

```powershell
.\start-tablehub.ps1 -Dev     # 后端 8080 + Vite 5173
```

## 配置

全部走环境变量，改完重启生效。

| 变量 | 默认 | 说明 |
| --- | --- | --- |
| `TABLEHUB_BIND` | `127.0.0.1` | 监听地址 |
| `TABLEHUB_LOCAL_ONLY` | `true` | 只允许本机访问 |
| `TABLEHUB_STUDENT_MODE` | `open` | `open` 免密（仅本机）/ `password` 学号 + 密码 |
| `TABLEHUB_ACTIVATION_DAYS` | `7` | 学生激活码有效期（天） |
| `TABLEHUB_TOKEN_HOURS` | `12` | 登录令牌有效期（小时） |
| `TABLEHUB_SEED_ADMINS` | `admin:管理员` | 首次启动创建的管理者，`username:姓名`，逗号分隔 |
| `TABLEHUB_CORS_ORIGINS` | `http://127.0.0.1:5173,...` | 允许跨域的前端来源，不要写 `*` |
| `TABLEHUB_TRUSTED_PROXIES` | 空 | 可信反代地址，只有来自这些地址的 `X-Forwarded-For` 才采信 |
| `TABLEHUB_LOG_KEEP_DAYS` | `90` | 检索日志保留天数 |
| `TABLEHUB_SINGLE_INSTANCE` | `true` | 单实例锁（H2 只允许一个进程） |

数据库、日志、备份等运维细节见 [docs/运维部署手册.md](docs/运维部署手册.md)。

## 安全边界（重要）

- **默认只服务本机**。学生免密登录只在「能坐到这台电脑前的人本来就是使用者」的前提下成立；把端口开到局域网，等于把所有人的答案交给任何知道学号的人。
- 对外开放必须同时满足：`TABLEHUB_STUDENT_MODE=password`、`TABLEHUB_BIND=0.0.0.0`、`TABLEHUB_LOCAL_ONLY=false`，并套 HTTPS 反向代理。`local-only=false` 与免密模式同时出现时，程序会**拒绝启动**。
- 反向代理模板见 `deploy/Caddyfile.example`、`deploy/nginx.conf.example`；记得把反代地址填进 `TABLEHUB_TRUSTED_PROXIES`。
- 仓库不含任何真实账号、口令、数据库或原始表格。若发现泄露，请按 [SECURITY.md](SECURITY.md) 私下联系，不要开公开 issue。

## 测试

```bash
cd backend && mvn -B test
```

覆盖登录鉴权、越权边界、限流、解析、学生激活码与密码模式、启动护栏等 21 个用例，使用 H2 内存库，不碰真实数据。

## 目录结构

```
tablehub/
├── backend/            Spring Boot 后端（src/main/java/com/tablehub）
├── frontend/           Vue 3 + Vite 前端
├── sql/                MySQL 建表与迁移脚本
├── deploy/             反向代理模板（Caddy / Nginx）
├── docs/               运维部署手册
├── start-tablehub.ps1  启动（自动生成密钥、注入环境变量）
├── stop-tablehub.ps1   停止
├── backup-tablehub.ps1 备份
└── build-release.ps1   构建发布包
```

## 许可证

[MIT](LICENSE)
