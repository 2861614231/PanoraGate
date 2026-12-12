# 社区版发行：从源码到安装包

**只想试装？** 打开项目根目录下的 `dist/v0.1.0-alpha.1/`，选择文件名带 `offline-amd64` 的压缩包，复制到 Linux x86_64 测试机。无需拉取应用镜像或重新编译。`online` 包只有安装文件，应用镜像未发布时不能单独使用。两个包都不要上传到公共服务，先完成许可和实机验证。

## 一、拿到包后怎么用

在 Linux 测试机把离线包和 `SHA256SUMS` 放在同一个目录，从这个目录执行。WSL 也可以：先进入项目根目录对应的 Linux 路径，再 `cd dist/v0.1.0-alpha.1`。以下步骤会新建一个安装实例，不要指向已有部署。

```bash
# 取出离线包这一行，避免检查未复制的在线包
grep '  panoragate-v0.1.0-alpha.1-offline-amd64.tar.gz$' SHA256SUMS | sha256sum -c -
# 在当前 Linux 用户的主目录中新建解压目录
mkdir -p ~/pg-demo
tar -xzf panoragate-v0.1.0-alpha.1-offline-amd64.tar.gz -C ~/pg-demo
cd ~/pg-demo/panoragate-v0.1.0-alpha.1-offline-amd64
bash verify.sh
sudo bash install.sh
```

第一步如校验失败，请停止，不要继续。校验文件必须来自可信渠道。`install.sh` 会请求确认、导入镜像、生成密钥，提示把主密钥独立备份后才继续启动。默认路径 `/opt/panoragate`，地址 `http://127.0.0.1:8088`。在单独受控终端读取 `secrets/server/PANORAGATE_BOOTSTRAP_ADMIN_PASSWORD`；不要把密码粘贴到聊天或工单。

以后在解压目录执行 `sudo bash status.sh`、`sudo bash stop.sh`、`sudo bash start.sh`。也可以进 `/opt/panoragate/releases/0.1.0-alpha.1/` 运行管理命令。自定义实例、HTTPS、备份、升级见[包内安装手册](templates/README.md)。

## 二、开发者怎么重新打包

在仓库根目录运行。要求 Linux、Python 3.10+、Bash、GNU tar、gzip、同架构本地 Docker Engine 与 Compose 2.24.4+，以及足够的临时磁盘空间。首次构建需访问基础镜像、Maven 与 npm 依赖源。脚本不会创建 Git 标签、提交代码、登录镜像仓库、推送镜像或创建 GitHub Release。

```bash
# 只生成本机架构离线包。默认不带本地桌面二进制，关闭 RDP/VNC。
bash release/scripts/build.sh

# 或者：带桌面运行时，同时生成未来指向指定仓库的在线包。
# 下面是另一种构建方式，不要在同一输出目录重复生成同一版本。
bash release/scripts/build.sh --desktop --registry ghcr.io/2861614231
```

- `--desktop` 需要先按[桌面运行时说明](../docs/DESKTOP.md#原生构件与验收)准备实际架构的原生库。构建时只收集当前架构，执行 RDP JNI、回放、RDP/VNC 审计自检。缺失或加载失败即停止，不会假装支持。
- 默认复用 `deploy/docker/` 的多阶段镜像构建。`--host-tools` 改用 Linux 本机 JDK 21、Maven、Node 24、npm 编译后，再使用相同的 Dockerfile 运行阶段。可传 `--maven-settings /path/settings.xml --maven-repo /path/repository`。不要将凭据写入发行目录。WSL 注意用 Linux 版 Node/npm。
- `--output /var/tmp/pg-artifacts` 可替换默认 `dist`；已有同名版本目录时拒绝覆盖。`--repack` 只适用于本机刚构建的相同版本、架构和桌面选项，复用 `panoragate-build/{server,web}` 标签重新制作包，不会把源代码变更编进旧镜像。
- 只使用同架构原生构建。AMD64 和 ARM64 要分别在相应机器制作和验收，不修改文件名冒充另一种架构。
- 打包会跳过 Maven 测试，不等于质量检查通过。发布前按[开发指南](../docs/DEVELOPMENT.md#自动化检查)运行测试并做下面的离线安装验收。

## 三、每个文件干什么

| 文件 | 用途 |
|---|---|
| [VERSION](../VERSION)、[CHANGELOG.md](../CHANGELOG.md) | 下一次构建修改版本号与更新说明。版本号不带 `v` |
| [scripts/stage.py](scripts/stage.py) | 临时复制需要的源文件，将版本写入 Maven、Spring、前端包信息和页面 meta，开发目录不变 |
| [scripts/build.py](scripts/build.py) | 编译两张应用镜像，复用基础 Compose 的网络、健康检查、密钥与挂载；移除 `build`，验证服务范围 |
| [templates/manager.py](templates/manager.py) | 安装、启停、备份和升级共用的逻辑，打包器为每个命令生成 `.sh` 入口 |
| `release.json`、`FILES.sha256` | 包内镜像、平台、迁移清单和逐文件摘要，离线包额外核对镜像 ID |
| `dist/v版本号/` | 生成的压缩包和 `SHA256SUMS`；忽略 Git，不含本地业务数据或部署密钥 |

源码 Compose、安装器管理的实例是两种独立部署方式，不要交叉初始化。每次部署要使用独立目录、项目名和端口。备份采用原有 `panoragate-offline-v2` 格式；只有版本递增、架构和桌面选项一致、SQL 清单完全一致时才允许自动升级。切换失败不会自动回滚数据库。

## 四、验证一个可信的本地包

在专用 Linux Docker 测试机运行；脚本会加载镜像、创建一次性项目、生成临时密钥、启动四个服务、验证前后端版本与未登录响应、测试防重复安装、停机备份、再次启动及主密钥保留。结束时移除临时容器和数据，保留本机镜像。不要用此脚本运行来路不明的包。

```bash
python3 -B release/tests/test_release.py
sudo python3 -B release/tests/smoke.py dist/v0.1.0-alpha.1/panoragate-v0.1.0-alpha.1-offline-amd64.tar.gz
```

## 五、暂不公开分发

在线包中的 `ghcr.io/<命名空间>/panoragate-{server,web}:<版本号>` 是将来约定的镜像名，不代表仓库中已有相应镜像。发布前核实仓库、版本与可见性，并按[第三方来源与声明](../README.md#第三方来源与声明)核对自研代码、FreeRDP、FFmpeg/libx264、基础镜像等实际组件的许可证、NOTICE 和对应源码。当前阶段不包含 GitHub Actions、GHCR 推送、制品签名或自动发布。
