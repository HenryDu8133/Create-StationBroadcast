<p align="center"><img src="docs/images/logo.png" width="220" alt="Create: StationBroadcast logo"></p>

# Create: StationBroadcast 车站广播系统

*vibe-coding

面向 Minecraft **NeoForge 1.21.1** 与 **Create 6** 的车站/列车广播模组。它监听 Create 列车与
Create Railways Navigator（CRN）的运行状态，在进站、到站、发车、关门、晚点等时机，通过
摆放在世界里的音箱播放由「音频 token」拼装而成的播报；同时提供广播主机与控制台，用于手动
广播、文本转语音、空闲自动播放和音箱管理。

![四种音箱模型](docs/images/speakers-showcase.png)

- 显示名称：`Create: StationBroadcast`
- 模组 ID：`create_stationbroadcast`
- 作者：`Henry_Du`
- 版本：`2.3.2`
- 运行环境：NeoForge 21.1.219+ / Minecraft 1.21.1 / Java 21

***

## 演示视频

<video controls muted loop playsinline width="900" src="docs/media/demo.mp4"></video>

![演示动图](docs/images/demo.gif)

***

## 功能概览

### 列车自动播报

服务端每 2 tick 扫描一次 Create 列车，结合 CRN 的时刻表、到站 ETA、发车倒计时与运行状态触发播报：

| 类型                   | 说明                        |
| -------------------- | ------------------------- |
| 进站预告                 | 按 CRN 预计到站秒数触发，可回退到剩余距离判断 |
| 到站 / 终到              | 到站时记录状态并驱动后续发车与关门逻辑       |
| 发车                   | 列车离站时播报下一站                |
| 关门提示                 | 优先按时刻表发车倒计时播报，其次按列车起步速度兜底 |
| 晚点信息                 | 与 CRN 延误联动，带防刷屏冷却         |
| 信号等待 / 时刻表等待 / 时刻表完成 | 运行状态类播报                   |
| 运行状态                 | 失去路径 / 恢复运行               |
| 线路受阻 / 脱轨告警          | 异常状态提示                    |
| 其他                   | 观测点、途经点等扩展类型              |

播报优先级：自动播报 `1~3`，手动广播在基数 `100` 之上叠加档位，因此手动广播永远可以打断自动播报。

### 广播主机（Broadcast Host）

- 绑定站点编号（如 `CK`、`CK-01`），按编号自动关联 Create 车站
- 音箱绑定、总输出推子（0\~2）、预设音频、站点音频映射
- 内置音频库面板、模板编辑器、列车状态与广播日志
- 面板指示灯随本主机管辖区内的音箱播放状态自动点亮

<img src="docs/images/broadcast-host.png" width="480" alt="广播主机">

### 广播控制台（Broadcast Console）

- 监控本站列车列表（车次、状态、ETA、晚点、站台、时刻）
- 手动播报进站预告 / 关门提示
- 文本转语音（中文 / 日文），先响提示音再播语音
- 手动播放预设音频与提示音
- 配置「空闲自动播放」列表：站点音箱空闲达到设定秒数后按顺序循环播放

<img src="docs/images/broadcast-console.png" width="440" alt="广播控制台">

### 音箱

提供 4 种外观共用同一方块实体与逻辑：音柱、对讲音箱、吊挂式号角喇叭、挂壁式号角喇叭。

- 可绑定多个站点名，右键打开配置界面（绑定站点、自定义名称、本音箱音量）
- 可听范围为音箱中心 **20 格球形**；音量衰减交给原版声音引擎
- 支持停用（静音并持久保存），停用后跳过所有播报
- 特殊区域 `大厅` / `大厅@<主机编号>`：只参与「进站预告」，并按主机编号分区，避免串台

![四种音箱](docs/images/speakers-showcase.png)

| 音柱 | 对讲音箱 |
| --- | --- |
| ![音柱](docs/images/speaker-pillar.png) | ![对讲音箱](docs/images/speaker-intercom.png) |

| 吊挂式号角喇叭 | 挂壁式号角喇叭 |
| --- | --- |
| ![吊挂式号角喇叭](docs/images/speaker-horn.png) | ![挂壁式号角喇叭](docs/images/speaker-wall-horn.png) |


### 活字印刷术音频系统（Live-Typesetting）

播报不是固定音频文件，而是一串 token（例如 `ksts` + `ja-CE-01` + `ch-CE-01` + `ja-1150`）：

- 客户端按 `custom → HTTP 缓存 → Music/Voice/Beep/Station` 三层查找本地音频
- 缺失的 token 在后台下载并缓存，支持 **边下边播**、断点续传与 MD5 校验
- 整场播报的所有片段在客户端拼成一条连续 PCM 流交给声音引擎，段间无停顿
- 走进/走出音箱范围只移动声源与静音，不重播；中途进入的玩家按服务端进度接上
- 服务器没有音频文件也能播：服务端只下发 token 与远端 URL

***

## 环境要求

| 依赖                             | 版本                                  |
| ------------------------------ | ----------------------------------- |
| Minecraft                      | 1.21.1                              |
| NeoForge                       | 21.1.219 及以上                        |
| Create                         | 6.0.10 及以上                          |
| Create Railways Navigator（CRN） | 1.21.1-beta-0.10.0-C6（必需，提供时刻表 API） |
| Java                           | 21                                  |

> 客户端与服务端都需要安装本模组；音频下载发生在客户端。

***

## 快速上手

1. **摆放音箱**：手持音箱物品右键可绑定站点名（Shift+右键清除），放下后右键音箱可继续编辑绑定与音量。
2. **放置广播主机**：右键打开界面，填写站点编号（如 `CK`）与中文名，保存后会自动扫描并关联该编号下的 Create 车站。
3. **放置广播控制台**：绑定同一站点编号后即可查看列车、手动播报与配置自动播放。
4. **配置音频来源**：在客户端执行 `/create_stationbroadcast audio repo save <URL> [分支]`，或在
   `config/create_stationbroadcast-common.toml` 的 `audioRepo` 段填写远端地址。没有远端也可以把音频直接放进
   `config/create_stationbroadcast/audio/` 下的分类目录。

***

## 音频库约定

### token 命名

| 前缀 / 名称                   | 用途       |
| ------------------------- | -------- |
| `ksts`、`fc1`、`doorwarn` 等 | 提示音 / 门铃 |
| `ch-<站码或车次>`              | 中文语音     |
| `ja-<站码或车次>`              | 日文语音     |
| `music-*`、`bgm*`、`ost-*`  | 背景音乐     |
| 含 CJK 字符的 token           | 车站名录音    |

### 本地目录结构

```
config/create_stationbroadcast/audio/
├── custom/          玩家自定义覆盖（最高优先级）
├── Music/ Voice/ Beep/ Station/   资源包默认音频（Station 优先级最高）
```

HTTP 缓存位于 `config/create_stationbroadcast/cache/audio/<类别>/`，与远端目录结构保持一致，可直接相互拷贝。

### 可选：伴生管理端接口

模组可对接一套静态音频托管 / 管理服务（不配置时相关功能自动禁用）：

| 接口                                                                               | 用途                         |
| -------------------------------------------------------------------------------- | -------------------------- |
| `GET /api/mod/audio-index`                                                       | 音频清单（token、URL、hash、分类、版本） |
| `GET /api/mod/name-map`                                                          | 站点 / 线路中英文名称映射             |
| `POST /api/mod/train-report`                                                     | 上报车次名，触发缺失车次语音生成           |
| `POST /api/mod/tts`                                                              | 文本转语音                      |
| `POST /api/mod/station-report/batch`、`/api/mod/station-offline`、`/api/mod/event` | 站点心跳与事件上报（可选）              |

如服务端要求鉴权，可设置环境变量 `MOD_API_TOKEN`。

***

## 模板系统

播报内容由模板决定，按以下顺序取第一个命中项：

1. `config/create_stationbroadcast/stations/<站点>.json` —— 站点覆盖
2. 数据包 `data/<命名空间>/create_stationbroadcast/templates/<类型>.json` 或内置 `all.json`
3. 代码内置的默认序列

模板示例：

```json
{
  "approaching": "ksts ja-{platform} ja-{terminal} ch-{platform} ch-{terminal}",
  "enabled": { "departure": false }
}
```

可用占位符包括 `{train_name}`、`{current_station}`、`{next_station}`、`{terminal}`、`{line}`、
`{platform}`、`{delay_minutes}`、`{delay_reason}` 等；渲染后为空的片段会被自动丢弃。

***

## 配置文件与数据目录

| 路径                                             | 说明                           |
| ---------------------------------------------- | ---------------------------- |
| `config/create_stationbroadcast-common.toml`            | 探测阈值、音量、音高、音频仓库、事件开关等        |
| `config/create_stationbroadcast/host_profiles.json`     | 广播主机/控制台配置：站点、预设、音箱绑定、自动播放列表 |
| `config/create_stationbroadcast/overrides.json`         | 通过命令持久化的音频仓库设置               |
| `config/create_stationbroadcast/stations/*.json`        | 站点级模板与开关覆盖                   |
| `config/create_stationbroadcast/audio-index-cache.json` | 音频清单缓存                       |
| `config/create_stationbroadcast/name-map-cache.json`    | 站名映射缓存                       |
| `config/create_stationbroadcast/list.txt`、`line.txt`    | 站码 → 中文名、站码前缀 → 线路名          |
| `config/create_stationbroadcast/cache/audio/`           | 下载的音频缓存                      |

主要配置段：`detection`（探测阈值与冷却）、`announcement`（语言、音量、音高）、`audioRepo`（远端音频）、
`speaker`（指示灯时长）、`audio`（本地音频目录、线路名）、`events`（各播报类型总开关）。

***

## 客户端命令

```
/create_stationbroadcast tb                       查看版本与命令帮助
/create_stationbroadcast audio status             查看音频仓库与下载统计
/create_stationbroadcast audio rescan             重建本地音频索引
/create_stationbroadcast audio clear              清空 HTTP 音频缓存
/create_stationbroadcast audio get <token>        后台下载指定音频
/create_stationbroadcast audio repo show          查看当前音频仓库设置
/create_stationbroadcast audio repo open          打开配置目录
/create_stationbroadcast audio repo set <URL> [分支]    仅本次会话生效
/create_stationbroadcast audio repo save <URL> [分支]   写入 overrides.json 永久保存
```

***

## 多人游戏说明

- 服务端负责列车检测、播报派发、音箱状态与音频清单；客户端只负责解码与播放。服务端未安装本模组时客户端无法收到播报。
- 音频文件由玩家客户端自行下载并缓存，不占用服务端带宽；未缓存时会按需流式播放。
- 对列车状态轮询、音频清单刷新、文本转语音、手动播放等由客户端发起的重请求均做了服务端限流，
  避免刷包导致的卡顿；同时所有交互都要求玩家位于广播主机/控制台 64 格内，音频仓库地址修改仅限管理员。
- 站点心跳上报在服务端主线程收集数据、后台线程发送 HTTP，避免跨线程访问方块实体。
- 服务器停止时会清空音箱、主机、控制台索引与收听状态，换存档不会残留旧状态。

***

## 从源码构建

`libs/` 目录内置了构建所需的本地依赖（CRN、DragonLib、JAAD），其余依赖通过 Gradle 解析。

```bash
# Windows
gradlew.bat build

# Linux / macOS
./gradlew build
```

产物位于 `build/libs/create_stationbroadcast-2.3.2.jar`。开发环境可直接运行：

```bash
gradlew.bat runClient
gradlew.bat runServer
```

***

## 目录结构

```
src/main/java/com/trainbroadcast/
├── announcement/   模板、音频清单、站点心跳等核心逻辑
├── block/          方块与方块实体（音箱、主机、控制台）
├── client/         客户端界面、音频拼接与流式播放
├── command/        客户端命令
├── item/           音箱物品与绑定 NBT
└── network/        全部网络包（播放、配置、状态、TTS 等）
src/main/resources/
├── assets/create_stationbroadcast/   模型、贴图、语言文件
└── data/create_stationbroadcast/     战利品表、内置模板
```

***

## 已知限制

- 依赖 CRN 的时刻表数据；未安装 CRN 时依赖时刻表的播报（进站 ETA、关门倒计时等）会退化为距离/速度判断或跳过。
- 信号等待类播报因上游 API 变更暂时停用，保留配置项。
- 音频需自行准备并遵守相应版权；模组不内置任何语音素材。

***

## 许可证

本项目以 [MIT License](LICENSE) 开源，允许自由使用、修改与再分发，但需保留原始版权与许可声明。

仓库：<https://github.com/HenryDu8133/Create-StationBroadcast>
