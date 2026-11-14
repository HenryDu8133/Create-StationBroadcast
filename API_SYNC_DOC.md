# StationBroadcastDisplayCN - 服务端同步文档

本文档描述服务端（音频管理台与展示台）与客户端（Train Broadcast 模组）之间的数据交互格式和同步要求。

## 1. 自动同步逻辑
模组会在广播主机界面填入 音频服务根地址（例如：http://audioapi.fse-media.group）。
模组内部会有一个守护线程（Daemon Thread），**每隔 5 分钟**自动向该地址请求音频清单。

## 2. 音频清单接口 (Audio Index API)

服务端必须提供以下 API 供模组获取最新的音频文件及分类：

**Endpoint**: GET /api/mod/audio-index

**请求参数 (可选)**:
- `version`: 模组上一次同步的清单版本号（如 c48dc2ae330e83b4）。如果服务端发现清单没有变化，可以直接返回未改变标志，无需下发全量数据，节省带宽。
- hash: 传 1 表示请求 MD5 校验和（目前模组增量更新音频会验证该字段）。

**成功响应 (JSON)**:
`json
{
  "success": true,
  "unchanged": false,
  "version": "v_20261114_01",
  "sourceUrl": "http://audioapi.fse-media.group",
  "notice": "音频清单同步成功",
  "categorizedTokens": {
    "voice": ["ch-1", "ch-2", "ch-delay1"],
    "beep": ["beep-ding", "beep-warn"],
    "station": ["station-a", "station-b"],
    "music": ["bgm-arrival"]
  }
}
`

**未改变响应 (JSON)**:
`json
{
  "success": true,
  "unchanged": true,
  "version": "v_20261114_01",
  "sourceUrl": "http://audioapi.fse-media.group",
  "notice": "无需更新",
  "categorizedTokens": {}
}
`

## 3. 音频下发路径
模组播放时，当模板中遇到 Token（如 ch-1），如果在 category 为 `voice`，模组会自动向服务器请求直链：
GET /media/audio/voice/ch-1.wav

服务端必须保证所有通过 /api/mod/audio-index 下发的 token 都能在 /media/audio/<category>/<token>.wav 路径下被访问到，且格式为标准的 16-bit PCM WAV 文件（建议采样率 44100Hz，单声道/双声道）。

## 4. 与 Create 联动的数据要求
- 车站编号：服务端在管理界面上创建车站时，其编号（如 Station_A）必须与游戏中玩家在广播主机 GUI 填写的“车站编号”**完全一致**。
- 站台编号：服务端配置的站台编号必须为 p1, p2, p3 等，这与游戏中音箱命名后缀对应。

## 5. 模组上行信号接口 (Station Uplink API)

模组通过 HTTP 上报车站数据，作为车站数据的**主来源**；CC: Tweaked 客户端保留，但降级为音频下行执行通道。

**鉴权（可选）**：服务端设置环境变量 `MOD_API_TOKEN` 后，所有上行请求必须携带 Token，可通过请求头 `x-mod-token: <token>` 或请求体字段 `token` 传递；未设置则不校验。

### 5.1 车站注册 / 心跳上报

**Endpoint**: POST /api/mod/station-report

**请求体 (JSON)**:
```json
{
  "stationName": "01-01 北京站",
  "stationCode": "bjz",
  "stationPlatform": "1",
  "stationVersion": "v1.0.0",
  "hasStationPeripheral": true,
  "stationPeripheralSide": "left",
  "hasBlockReader": false,
  "hasCreateTarget": true,
  "identityMode": "host",
  "upcomingTrains": [],
  "upcomingCount": 0,
  "currentTrain": null,
  "tickRate": 20,
  "syncedAt": 1763100000000
}
```
- `stationName` 必填；其余字段均为可选，缺省时沿用节点既有值。
- 建议模组**周期性**（如每 30 秒）上报一次作为心跳；服务端在 `MOD_NODE_TTL_MS`（默认 90 秒）内未收到上报即视为离线。

**成功响应 (JSON)**:
```json
{ "success": true, "stationName": "01-01 北京站", "nodeId": "...", "online": true, "lastSeen": 1763100000000 }
```

### 5.2 批量上报

**Endpoint**: POST /api/mod/station-report/batch

**请求体 (JSON)**: `{ "stations": [ { ...单条上报字段... }, ... ] }`

**成功响应 (JSON)**: `{ "success": true, "count": 2, "results": [ { "stationName": "...", "nodeId": "...", "success": true, "online": true } ] }`

### 5.3 车站离线通知

模组节点没有 WebSocket 断线事件，需由模组显式通知离线。

**Endpoint**: POST /api/mod/station-offline

**请求体 (JSON)**: `{ "stationName": "01-01 北京站" }`

**成功响应 (JSON)**: `{ "success": true, "stationName": "...", "affected": 1 }`

### 5.4 广播触发事件（仅接收并记录）

**Endpoint**: POST /api/mod/event

**请求体 (JSON)**:
```json
{ "stationName": "01-01 北京站", "event": "arrived", "trainNo": "G123", "train": { "no": "G123" } }
```
- `event` 取值：`approaching` / `arrived` / `delayed` / `departing`（其它值也会被记录并标注“未识别事件”）。
- 服务端**仅接收并写入日志，不会触发任何二次广播或状态变更**。

**成功响应 (JSON)**: `{ "success": true, "received": "arrived", "stationName": "01-01 北京站", "recorded": true }`


