# CC-StationBroadcast 广播模板文档

> 整理自 [CloudServer/server.js](file:///d:/TaoYuan2023_HSTG/HSTG/Lua/StationBroadcastDisplayCN/CloudServer/server.js) 现有实现
> 基线版本：v1.0.118 ｜ 最后更新：2026-11-13

---

## 一、总览

当前**没有独立的模板文件**，所有广播模板都硬编码在服务端 `server.js` 的 4 个 handler 中，按数组顺序拼接后由 FFmpeg 合成 WAV 播放。

| # | 模板 | 代码入口 | 触发条件 | 优先级 | interruptMode | 冷却 |
|---|------|----------|----------|--------|---------------|------|
| 1 | 进站预告 | [handleTrainApproaching](file:///d:/TaoYuan2023_HSTG/HSTG/Lua/StationBroadcastDisplayCN/CloudServer/server.js#L3005-L3052) | 列车进入检测圈并稳定 5 秒 | 2 | `ifLower` | 120 s |
| 2 | 延误 / 停运告警 | [handleTrainAlert](file:///d:/TaoYuan2023_HSTG/HSTG/Lua/StationBroadcastDisplayCN/CloudServer/server.js#L3054-L3121) | `delay > 0` 或 `cancelled = true` | 1 | `ifLower` | 300 s |
| 3 | 到达广播 | [handleTrainArrival](file:///d:/TaoYuan2023_HSTG/HSTG/Lua/StationBroadcastDisplayCN/CloudServer/server.js#L3123-L3203) | 列车在站 上升沿 | 3 | `all` | — |
| 4 | 发车广播 | [handleTrainDeparture](file:///d:/TaoYuan2023_HSTG/HSTG/Lua/StationBroadcastDisplayCN/CloudServer/server.js#L3205-L3272) | 列车离站 下降沿 | 3 | `all` | — |
| 5 | 临时广播 | [publish](file:///d:/TaoYuan2023_HSTG/HSTG/Lua/StationBroadcastDisplayCN/CloudServer/server.js#L4637-L4655) | 后台手动发布 | 0 / 2 | `none` / `all` | — |

---

## 二、模板变量

模板里的 `${xxx}` 为运行时填充的 token 片段，来源如下：

| 变量 | 含义 | 取值逻辑 |
|------|------|----------|
| `finalPlatform` | 站台号 | `data.stationPlatform` 去除非数字字符，为空兜底 `'1'` |
| `lineCode` | 线路名 | `data.lineCode`，缺省取 `stationCode.split('-')[0]` |
| `destCode` | 终点站站码 | `resolveStationAudioCode(destCode, destination)`，失败兜底 `'UNK'` |
| `finalNextCode` | 下一站站码 | 有下一站时 `resolveStationAudioCode(nextCode, nextStation)` 或 `getStationCodeFromName()`，否则为 `null` |
| `beep` / `departureBeep` | 发车提示音 | `data.departureBeep`，默认 `'fc1'` |
| `d` | 延误分钟数 | `Math.max(1, Math.round(delay))` |
| `jaReason` / `chReason` | 延误原因 token | 见下方「原因归一化」 |

**原因归一化**（[L3075-L3080](file:///d:/TaoYuan2023_HSTG/HSTG/Lua/StationBroadcastDisplayCN/CloudServer/server.js#L3075-L3080)）：

```
reason 为空 或 等于 'delay'  → default_delay
中文段 且 reason === 'train' → delaytrain
其余情况保持原 token（prev / prio / signal / track / staff / ops / special / oos …）
```

---

## 三、模板明细

### 3.1 进站预告

[L3025-L3028](file:///d:/TaoYuan2023_HSTG/HSTG/Lua/StationBroadcastDisplayCN/CloudServer/server.js#L3025-L3028) ｜ 不播报下一站名（尚未停靠，下一站未知）

```js
seq = ['ksts'];
seq.push('ja-fc1', `ja-${finalPlatform}`, 'ja-fc2', `ja-${destCode}`, 'ja-fc3');
seq.push('ch-fc1', `ch-${finalPlatform}`, 'ch-fc2', 'ch-fc3', `ch-${destCode}`, 'ch-fc4');
```

示例（1 站台，终点 CE13）：

```
ksts → ja-fc1 → ja-1 → ja-fc2 → ja-ce13 → ja-fc3
     → ch-fc1 → ch-1 → ch-fc2 → ch-fc3 → ch-ce13 → ch-fc4
```

### 3.2 延误告警

[L3087-L3094](file:///d:/TaoYuan2023_HSTG/HSTG/Lua/StationBroadcastDisplayCN/CloudServer/server.js#L3087-L3094)

```js
seq = ['ksts'];
seq.push('ja-delay1', `ja-${lineCode}`, `ja-${jaReason}`, 'ja-delay2', `ja-${d}min`, 'ja-delay3',
         'ch-delay1', `ch-${lineCode}`, 'ch-delay2', `ch-${chReason}`, 'ch-delay3', `ch-${d}`, 'ch-delay4');
```

示例（线路 CE，原因 prev，晚点 5 分钟）：

```
ksts → ja-delay1 → ja-CE → ja-prev → ja-delay2 → ja-5min → ja-delay3
     → ch-delay1 → ch-CE → ch-delay2 → ch-prev → ch-delay3 → ch-5 → ch-delay4
```

> 中文分钟数超过 9 时由服务端自动拆成单音串联（如 15 = `ch-1` + `ch-5` + `ch-min`）。

### 3.3 停运 / 取消告警

[L3082-L3086](file:///d:/TaoYuan2023_HSTG/HSTG/Lua/StationBroadcastDisplayCN/CloudServer/server.js#L3082-L3086) ｜ 不含站台号/站名（整趟车不走）

```js
seq = ['ksts'];
seq.push('ja-cancel1', `ja-${lineCode}`, 'ja-cancel2',
         'ch-cancel1', `ch-${lineCode}`, 'ch-cancel2');
```

示例（线路 CE）：

```
ksts → ja-cancel1 → ja-CE → ja-cancel2 → ch-cancel1 → ch-CE → ch-cancel2
```

### 3.4 到达广播（分两段）

**段 A · 关门提示音** [L3157-L3167](file:///d:/TaoYuan2023_HSTG/HSTG/Lua/StationBroadcastDisplayCN/CloudServer/server.js#L3157-L3167)

```js
departureSeq = [departureBeep /* 默认 fc1 */, 'ja-doorwarn', 'ch-doorwarn'];
```

> 此段不在服务端入队播放，只用于计算时长，并随 `train_arrival_ack` 的 `departureDuration` 下发给 Lua；Lua 端以 `departureDuration + 1.5s` 作为发车计时偏移（[station_broadcast.lua#L4444](file:///d:/TaoYuan2023_HSTG/HSTG/Lua/StationBroadcastDisplayCN/station_broadcast.lua#L4444)）。

**段 B · 主到达播报** [L3171-L3182](file:///d:/TaoYuan2023_HSTG/HSTG/Lua/StationBroadcastDisplayCN/CloudServer/server.js#L3171-L3182)

有下一站：

```js
seq = ['ksts'];
seq.push(`ja-${finalPlatform}`, 'ja-zt', `ja-${lineCode}`, `ja-${destCode}`, 'ja-to', 'ja-nextsta', `ja-${finalNextCode}`, 'ja-warn',
         `ch-${finalPlatform}`, 'ch-zt', `ch-${lineCode}`, 'ch-to', `ch-${destCode}`, 'ch-nextsta', `ch-${finalNextCode}`, 'ch-warn');
```

终点站（无下一站）：

```js
seq = ['ksts'];
seq.push(`ja-${finalPlatform}`, 'ja-zt', `ja-${lineCode}`, `ja-${destCode}`, 'ja-warn',
         `ch-${finalPlatform}`, 'ch-zt', `ch-${lineCode}`, 'ch-to', `ch-${destCode}`, 'ch-warn');
```

示例（1 站台，线路 CE，终到 TS01，下一站 CE14）：

```
段 B：ksts
     → ja-1 → ja-zt → ja-CE → ja-TS01 → ja-to → ja-nextsta → ja-CE14 → ja-warn
     → ch-1 → ch-zt → ch-CE → ch-to → ch-TS01 → ch-nextsta → ch-CE14 → ch-warn
```

终点站示例（去掉 nextsta 段）：

```
段 B：ksts
     → ja-1 → ja-zt → ja-CE → ja-TS01 → ja-warn
     → ch-1 → ch-zt → ch-CE → ch-to → ch-TS01 → ch-warn
```

### 3.5 发车广播

[L3239-L3251](file:///d:/TaoYuan2023_HSTG/HSTG/Lua/StationBroadcastDisplayCN/CloudServer/server.js#L3239-L3251)

有下一站：

```js
seq = [beep /* 默认 fc1 */, 'ja-doorwarn', 'ch-doorwarn'];
seq.push('ja-fc1', `ja-${finalPlatform}`, 'ja-fc2', `ja-${destCode}`, 'ja-fc3', 'ja-nextsta', `ja-${finalNextCode}`,
         'ch-fc1', `ch-${finalPlatform}`, 'ch-fc2', 'ch-fc3', `ch-${destCode}`, 'ch-nextsta', `ch-${finalNextCode}`);
```

终点站：

```js
seq = [beep /* 默认 fc1 */, 'ja-doorwarn', 'ch-doorwarn'];
seq.push('ja-fc1', `ja-${finalPlatform}`, 'ja-fc2', `ja-${destCode}`, 'ja-fc3',
         'ch-fc1', `ch-${finalPlatform}`, 'ch-fc2', 'ch-fc3', `ch-${destCode}`);
```

示例（1 站台发车，终到 CE13，下一站 CE14）：

```
fc1 → ja-doorwarn → ch-doorwarn
    → ja-fc1 → ja-1 → ja-fc2 → ja-ce13 → ja-fc3 → ja-nextsta → ja-ce14
    → ch-fc1 → ch-1 → ch-fc2 → ch-fc3 → ch-ce13 → ch-nextsta → ch-ce14
```

### 3.6 临时广播

不走 token 数组模板，而是两段 WAV 直接 FFmpeg 拼接：

```
prefix 提示音（默认 lsts）  +  内容 WAV（上传 / TTS 生成）
```

优先级与打断（[L4652-L4655](file:///d:/TaoYuan2023_HSTG/HSTG/Lua/StationBroadcastDisplayCN/CloudServer/server.js#L4652-L4655)）：

| urgency | priority | interruptMode | 被打断后 |
|---------|----------|---------------|----------|
| `emergency` | 2 | `all` | 不续播 |
| `normal` | 0 | `none` | 排队续播（`requeueOnPreempt`） |

---

## 四、优先级与打断规则

服务端优先级（大打断小），映射函数 [getInterruptModeForPriority](file:///d:/TaoYuan2023_HSTG/HSTG/Lua/StationBroadcastDisplayCN/CloudServer/server.js#L857-L861)：

| 优先级 | interruptMode | 场景 |
|--------|---------------|------|
| 3 | `all` | 到达 / 发车 广播 |
| 2 | `ifLower` | 进站预告、紧急临时广播 |
| 1 | `ifLower` | 延误 / 停运 告警 |
| 0 | `none` | 普通临时广播、背景音乐 |

```
priority >= 3 → 'all'
priority >= 1 → 'ifLower'
其余        → 'none'
```

---

## 五、Token 速查

```
<语言前缀>-<词干>[.wav]

语言前缀：ch- = 中文，ja- = 日文，无前缀 + 数字 = 纯数字（服务端按语言自动补前缀）
```

| 词干 | 含义 |
|------|------|
| `ksts` | 通用开场提示音 |
| `fc1`~`fc4` | 语气/停顿填充音 |
| `zt` | "站台" |
| `to` | "开往" |
| `nextsta` | "下一站" |
| `doorwarn` | 关门警告（叮咚叮咚） |
| `warn` | 通用尾音提示 |
| `delay1`~`delay4` | 延误模板句 |
| `cancel1` / `cancel2` | 停运模板句 |
| `default_delay` | 晚点原因兜底 |
| `prev` / `prio` / `signal` / `delaytrain` / `special` | 各晚点/特殊原因 |
| `<数字>` | 站台号或晚点分钟数 |
| `<站码>` | 具体站名音（如 `ce13`、`TS01`） |
| `<线路码>` | 线路名（如 `CE`） |

服务端 [findAudioFileSmart](file:///d:/TaoYuan2023_HSTG/HSTG/Lua/StationBroadcastDisplayCN/CloudServer/server.js#L2151-L2213) 会做 7 级归一化匹配，缺 token 自动补 `silence-1s.wav`，不会中断整段广播。

---

## 六、模组复用建议

上述模板目前与 `server.js` 强耦合。若要给 Mod 复用，建议抽出为独立定义（如 `templates.json`），用占位符表示变量：

```json
{
  "approaching": ["ksts", "ja-fc1", "%platform%", "ja-fc2", "%dest%", "ja-fc3",
                  "ch-fc1", "%platform%", "ch-fc2", "ch-fc3", "%dest%", "ch-fc4"],
  "arrival_with_next": ["ksts", "ja-%platform%", "ja-zt", "ja-%line%", "ja-%dest%", "ja-to",
                        "ja-nextsta", "ja-%next%", "ja-warn", "ch-%platform%", "ch-zt",
                        "ch-%line%", "ch-to", "ch-%dest%", "ch-nextsta", "ch-%next%", "ch-warn"]
}
```

占位符：`%platform%` `%line%` `%dest%` `%next%` `%beep%` `%reason%` `%minutes%`。

音频库清单可通过 `/api/mod/audio-index` 获取（见 [MOD_INTRODUCTION.md](file:///d:/TaoYuan2023_HSTG/HSTG/Lua/StationBroadcastDisplayCN/MOD_INTRODUCTION.md) 6.1 节及服务端 `/api/mod/audio-index` 路由）。

---

*文档版本：v1.0 ｜ 基线：CC-StationBroadcast v1.0.118*
