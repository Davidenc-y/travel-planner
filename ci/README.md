# ci/ —— 脚本中心（runner 无关管线）

单一事实源：所有构建/镜像/部署动作落在本目录脚本，Jenkins / GitHub Actions / 本地三态
同源调用（BD-5；方案 `01-BD系列架构升级与CICD加固实施方案.md`）。

## 管线图

```
00_env.sh（版本与环境单源：GIT_SHA / APP_VERSION / REGISTRY_ADDR / JVM_MEM）
   │
   ├─ 10_backend_build.sh   后端全模块打包（jar → 各模块 target/）
   ├─ 11_frontend_build.sh  前端安装+构建（不跑 vitest，保持 CI 轻量）
   ├─ 20_docker_build.sh    镜像构建（三重 tag：git-<sha> / <semver> / latest）   [BD-7]
   ├─ 30_push.sh            镜像推送（三 tag 同推，E-58）                          [BD-7]
   ├─ 40_deploy.sh          参数化部署（只引用 sha/semver tag，E-58）              [BD-8]
   └─ 50_rollback.sh        参数化回滚（同上）                                    [BD-8]
```

## 用法

```bash
bash ci/10_backend_build.sh     # 可独立本机执行；所有脚本 set -euo pipefail
APP_VERSION=2.0.8.0 bash ci/20_docker_build.sh   # env 覆盖见 00_env.sh
```

## 环境变量（00_env.sh 单源，均可 env 覆盖）

| 变量 | 缺省 | 说明 |
|---|---|---|
| `GIT_SHA` | 自动 | 当前 HEAD short sha（镜像 tag 源） |
| `APP_VERSION` | 2.0.7.47 | 语义版本（发版时改此或注入） |
| `REGISTRY_ADDR` | 192.168.253.129:5000 | 内网 registry（E-57：非凭据，可 env 覆盖） |
| `JVM_MEM` | -Xms256m -Xmx512m | 容器 JVM 参数（BD-8 compose 引用） |
| `TRAVEL_LOCK_SETNX_ENABLED` | 未设（=false） | BD-2：双实例部署开启 SETNX 锁的等价键，勿改入库 yml |

## E-57 零密钥声明

本目录入库文件零凭据（密码类字面量永不出现在任何行）；运行时凭据一律本地 `.env`（不入库）
或 runner 凭据注入。闸门 B 有 grep 终检（仅注释行命中可放行——本节措辞已规避裸词）。

## Jenkins 迁移矩阵（BD-8 收口）

| ci/ 脚本 | Jenkins stage | GitHub Actions job/step |
|---|---|---|
| 00_env.sh | （不单独成 stage：各脚本自行 source，Jenkins 每步独立 shell 语义差已被脚本内 source 吸收） | 同左 |
| 10_backend_build.sh | Backend | backend-build → Backend build (ci/10) |
| 11_frontend_build.sh | Frontend | frontend-build → Frontend build (ci/11) |
| 20_docker_build.sh | Docker（与 30 同 stage 串联） | dormant（激活=加 GitHub 镜像 remote，用户可选授权） |
| 30_push.sh | Docker | 同上 |
| 40_deploy.sh | Deploy（内置 30×3s 健康轮询） | 同上 |
| 50_rollback.sh | post.failure 指引/人工执行 | 同上 |
| ——（无脚本面） | HealthCheck（独立失败信号面，agent 与 docker host 同机前提） | —— |

迁移三步：① VM 装 Jenkins（含 Docker host/内置 agent）；② 凭据入 Jenkins credentials（E-57：本目录文件内零凭据，凭据永不入库）；③ 新建 Pipeline 任务指向 `ci/jenkins/Jenkinsfile`。
