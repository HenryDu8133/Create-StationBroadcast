# 广播主机 (Train Broadcast) 服务端同步与配置文档

本文档描述了广播主机模组如何与服务端（如管理台/音频服务器）进行数据同步，以及车站、站台、音频配置的运作方式。

## 1. 音频索引服务 (Audio Index API)

广播主机不自带所有的音频文件，而是通过向服务器请求音频清单，在需要时按需下载或流式播放音频。

### 1.1 接口定义
**Endpoint**: `GET <音频服务根地址>/api/mod/audio-index`
**说明**: 返回整个音频库清单及版本号。
**请求参数**:
- `version` (可选): 客户端上一次拉取的版本号。如果服务端发现版本未变，可返回 `{ "unchanged": true }`。
- `hash` (可选): 如果为 `1` 或 `0`，可用于控制是否计算/返回 MD5 校验和。

### 1.2 响应格式 (JSON)
```json
{
  "success": true,
  "unchanged": false,
  "version": "v2026.11.14",
  "sourceUrl": "http://audioapi.fse-media.group",
  "categorizedTokens": {
    "voice": ["ch-1", "ch-2", "ch-delay1"],
    "beep": ["beep-ding", "beep-warn"],
    "station": ["station-a", "station-b"],
    "music": ["bgm-arrival"]
  },
  "notice": "音频清单同步成功"
}
```

## 2. 车站与站台命名规范 (Naming Convention)

为了让主机能够自动管理音箱并准确播报，游戏内的音箱命名必须遵循以下规范：

### 2.1 音箱命名格式
音箱放置后，应使用命名牌或在 GUI 中指定其名称，格式为：
`<车站编号> <站台编号>`
- **示例**: `ch-01 p1`
- **解析**: 
  - `ch-01`：表示该音箱属于车站 `ch-01`。
  - `p1`：表示该音箱位于该车站的 `1号站台` (Platform 1)。

### 2.2 广播主机自动分配逻辑
1. 玩家在广播主机的 GUI 中设置当前主机的 **车站编号** (例如 `ch-01`)。
2. 广播主机会自动扫描其加载范围（或整个车站区域）内的所有音箱。
3. 凡是名称前缀匹配 `ch-01` 的音箱，都会被主机自动绑定，并根据后缀（如 `p1`）自动划入对应的站台分组。

## 3. Create 模组联动与广播触发 (Create API Integration)

广播主机将与 **Create** 及 **Create Railways Navigator (CRN)** 模组进行深度联动，实现全自动的车站广播。

### 3.1 监听与触发条件
主机将周期性读取 Create 列车的运行状态和时刻表 (Schedule)：
- **进站预告 (Approaching)**: 当列车距离目标车站剩余运行时间 < X 秒时触发。
- **到站 (Arrival)**: 当列车实体正式停靠在 Station 方块，并且车门打开时触发。
- **发车 (Departure)**: 列车即将离开车站，或时刻表倒计时 < Y 秒时触发。
- **延误 (Delay)**: 当列车未在预期时间内到达下一个节点，由 CRN 判定为延误时触发。

### 3.2 变量占位符 (Template Variables)
在事件模板中，可以使用以下占位符，广播主机会在播放前将其替换为对应的音频 Token：
- `{line}`: 线路名称 (如 `line-1`)
- `{platform}`: 站台编号 (如 `p1`)
- `{next_station}`: 下一站名称 (如 `station-b`)
- `{terminal}`: 终点站名称
- `{delay_minutes}`: 延误分钟数

## 4. 权限要求
- 设置远程音频服务根地址、保存全局事件模板，需要玩家拥有 **OP 2 级** 或更高权限。
- 普通玩家只能查看主机状态和已绑定的音箱，无法修改车站全局配置。
