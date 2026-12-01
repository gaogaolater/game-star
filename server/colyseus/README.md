# Game4 Colyseus 联机

## 单节点

在此目录用 Node.js 22 或更高版本启动。

```powershell
npm ci
npm start
```

应用里选「服务器创建房间」，输入两台设备都能访问的地址，例如 `http://192.168.1.20:2567`，然后用另一台扫码。请将示例 IP 换成实际的电脑局域网 IP。双方需先准备相同 ROM。

## 本机双节点

```powershell
$env:PUBLIC_HOST = '192.168.1.20'
docker compose up --build -d
```

可用端口 2567 或 2568 建房。两个节点使用同一 Valkey 实例，通过 Colyseus 的 RedisPresence 和 RedisDriver 共享匹配和房间定位。任何一个节点都可接收席位申请。应用根据返回的地址连接托管房间的节点。

## 跨机器

每个实例运行同一版本的服务，配置相同的 `REDIS_URL`，并用不同的 `PUBLIC_ADDRESS` 标明客户端可访问的节点地址，例如 `room-a.example.com` 和 `room-b.example.com`。地址只包含主机名和可选端口。生产环境在入口地址和各节点地址启用 TLS，反向代理须支持 WebSocket Upgrade 并保留原始 URL 路径及查询参数。Redis 或 Valkey 保持在私有网络。

Android 客户端使用入口地址发起建房和加入请求。入口可以负载均衡到任意节点，各节点的公开地址分别指向对应的游戏进程。运行中的房间保存在托管进程内。进程退出后，该房间的玩家需要重新建房。

## 输入转发

房间没有 Schema 状态。Colyseus 每 250 毫秒更新一次房间计时器，手柄输入和聊天在收到后立即转发。两端模拟器按相同帧号消费双方的输入。新版 Android 客户端预留四帧输入缓冲，在 60 FPS 下比旧版多约 33 毫秒输入延迟，用来吸收短时抖动。[Colyseus Netcode](https://docs.colyseus.io/netcode)

## 验证

`npm test` 启动临时服务器，用官方 SDK 验证双人房间。设置 `GAME4_TEST_REDIS_URL` 指向专用 Redis 或 Valkey 实例，可同时验证跨节点加入。
