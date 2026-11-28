# DSHA OneBot 转发服务 · 0.9.0 alpha 1

连接 DSHA 手机与 AstrBot 的 OneBot v11 反向 WebSocket。使用 Python 3.10+，本发布包提供普通进程和 systemd 部署，不提供 Docker 镜像。一个实例连接一台手机和一个 AstrBot 机器人；不调用模型、不保存聊天记录。

## 快速启动

在 AstrBot 创建 OneBot v11（aiocqhttp）反向 WebSocket 机器人，例如监听 `127.0.0.1:6201/ws`，设置独立令牌并绑定所需配置。

```bash
python3 -m venv .venv
.venv/bin/python -m pip install -r requirements.txt
cp .env.example .env
chmod 600 .env
# 编辑 .env，填写两个令牌。可用以下命令生成手机令牌：
.venv/bin/python -c 'import secrets; print(secrets.token_urlsafe(32))'
set -a
. ./.env
set +a
.venv/bin/python -B relay.py --bind 127.0.0.1 --port 6281 \
  --upstream "$ASTRBOT_UPSTREAM"
```

`.env` 由上面的 shell 或 systemd 加载，程序不会自动读取它。手机令牌至少 24 个 ASCII 字符；AstrBot 令牌仅保存在服务器。升级时同步 `relay.py`、`media.py`、`admin.py` 和整个 `web/`，保留自己的 `.env` 与 `state/`。

## 网页设置与 SSH 转发

管理页面默认只监听服务器 `127.0.0.1:6290`。在电脑上保持以下连接：

```bash
ssh -N -L 6290:127.0.0.1:6290 用户@服务器
```

浏览器打开 **http://127.0.0.1:6290**。本机端口冲突时可将左边的 `6290` 换成 `6291`。页面可修改上游地址与令牌，查看两端连接状态；没有命令执行或聊天记录接口。

设置按 `600` 权限原子保存到 `state/settings.json`，也可用 `--settings /绝对路径/settings.json` 指定位置。保存后的文件优先于环境变量与 `--upstream`。密钥留空表示保留原值；只有显式勾选才清除 AstrBot 令牌。修改配置会断开已有连接，再使用新配置重连。管理页验证本机 Host、同源请求和 CSRF，不要把管理端口暴露到公网。`--admin-port 0` 关闭网页。

## 手机连接与 TLS

将 `nginx.example.conf` 的域名和证书路径换成自己的配置，通过 Nginx 提供公网 `wss://域名:6280/ws`，转发到回环端口 `6281`。管理端口 `6290` 与 AstrBot 端口无需开放到公网。手机在远程机器人连接中填入 WSS 地址和手机令牌。

也可直接由 Python 提供 TLS：

```bash
.venv/bin/python -B relay.py --bind 0.0.0.0 --port 6280 \
  --cert fullchain.pem --key privkey.pem --upstream "$ASTRBOT_UPSTREAM"
```

证书须符合服务器域名或 IP 的 SAN，并通过 Android 信任链校验。直接 TLS 最低为 TLS 1.2。证书续期后重载 Nginx；直接 TLS 模式需重启 Python 服务。无证书的公开监听必须显式声明 `--behind-tls-proxy`，该选项本身不会加密连接。

## systemd 常驻服务

在 Linux 创建独立账号和目录，将文件解压到 `/opt/dsha-onebot`，按前文创建 `.venv`：

```bash
sudo useradd --system --home /var/lib/dsha-onebot --shell /usr/sbin/nologin dsha-relay
sudo install -d -o dsha-relay -g dsha-relay -m 700 /var/lib/dsha-onebot
sudo install -o root -g root -m 600 .env /etc/dsha-onebot.env
sudo install -m 644 dsha-onebot.service /etc/systemd/system/dsha-onebot.service
sudo systemctl daemon-reload
sudo systemctl enable --now dsha-onebot
sudo systemctl status dsha-onebot
```

服务账号需能读取 `/opt/dsha-onebot` 及其虚拟环境；只给状态目录写权限。服务默认使用回环 `6281/6290`，公网 TLS 由 Nginx 提供。日志查看：`journalctl -u dsha-onebot -n 50`。请按自己的路径修改服务文件；SSH 转发的用法不变。

## 可选媒体桥

默认关闭。需要 AstrBot 插件通过 HTTP(S) 下载视频或文件时，追加 `--media-origin https://bot.example.com:6280`，并保留示例 Nginx 中的 `/_dsha_media/` 路由。该路由将 HEAD 返回 405，以支持需要回退 GET 的插件；只执行 GET 的内网消费者可直接使用可达的受信地址。

媒体桥仅转换手机事件、`get_msg`、群历史及合并转发中的视频/文件地址，不执行转码或模型分析。临时 URL 是随机下载凭证，不要记录完整路径。单文件上限 16 MiB，每个连接最多 64 MiB / 64 项，有效期 1 小时；断连、令牌轮换后立即清理。最多同时下载 2 个文件，每次限时 30 秒，临时目录需可写。插件自己的下载缓存需自行管理。

## 排错与打包

- `401`：手机令牌不匹配；`400`：身份或请求头无效；`404`：路径错误。
- `1011`：上游连接失败或中断。确认 AstrBot 的地址、令牌、配置和插件状态。
- TLS 连接失败：检查证书 SAN、信任链、有效期与端口。
- 网页保存后修改 `.env` 无效：已保存的设置文件优先，使用网页更新配置。

`python -B package.py` 仅打包白名单源码、依赖、网页、普通部署示例和测试源码，生成 ZIP 及 SHA-256；不会读取私有 `.env`、状态文件或构建 Android APK。维护者可另行运行 `python -B -m unittest discover -p "test_*.py"`。
