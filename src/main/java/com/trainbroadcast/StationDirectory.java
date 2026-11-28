package com.trainbroadcast;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.mojang.logging.LogUtils;

import org.slf4j.Logger;

import net.neoforged.fml.loading.FMLPaths;

/**
 * 服务端站点/线路字典。
 *
 * <p>读取 {@code config/trainbroadcast/list.txt}（站码 → 中文站名）与
 * {@code config/trainbroadcast/line.txt}（站码前缀 → 线路名）。同时兼容
 * {@code Configuration/} 子目录以及游戏根目录下的同名文件。
 *
 * <p>支持的书写格式（大小写不敏感）：
 * <pre>
 * CK-01=深圳站
 * CK-01 深圳站
 * CK-01,深圳站
 * CK-01|深圳站
 * CK=1号线
 * CK-01,CK-02=1号线
 * </pre>
 */
public final class StationDirectory {

    /** 虚拟播放区域：绑定到该区域的音箱视为大厅音箱。 */
    public static final String HALL_REGION = "大厅";
    /** 分区大厅的键分隔符：{@code 大厅@CK-01} 表示只属于编号 CK-01 的大厅。 */
    private static final char HALL_SEPARATOR = '@';

    private static final Logger LOGGER = LogUtils.getLogger();
    private static final Pattern STATION_CODE =
        Pattern.compile("(?i)[a-z]{1,4}(?:-\\d+)+(?:/[a-z]{1,4}(?:-\\d+)+)*");
    private static final Pattern TRAILING_NUMBER = Pattern.compile("(\\d+)(?!.*\\d)");
    private static final long RELOAD_INTERVAL_MS = 2_000L;

    private static Map<String, String> stationNames = Map.of();
    private static Map<String, String> lineNames = Map.of();
    private static List<String> lineDisplayNames = List.of();
    private static long lastCheck;
    private static long lastStamp = -1L;

    /**
     * 按主机编号分区的大厅区域键，例如 {@code 大厅@CK-01}。
     *
     * <p>编号为空时退回全局「大厅」，用于没有编号的历史主机。
     */
    public static String hallRegionFor(String stationId) {
        String id = stationId == null ? "" : stationId.trim();
        return id.isEmpty() ? HALL_REGION : HALL_REGION + HALL_SEPARATOR + id;
    }

    /** 是否是「大厅」区域（含分区大厅 {@code 大厅@CK-01}）。 */
    public static boolean isHallRegion(String region) {
        if (region == null)
            return false;
        String trimmed = region.trim();
        return trimmed.equals(HALL_REGION)
            || trimmed.startsWith(HALL_REGION + HALL_SEPARATOR);
    }

    /** 分区大厅键里绑定的主机编号；全局「大厅」返回空串。 */
    public static String hallStationId(String region) {
        if (region == null)
            return "";
        String trimmed = region.trim();
        if (!trimmed.startsWith(HALL_REGION + HALL_SEPARATOR))
            return "";
        return trimmed.substring(HALL_REGION.length() + 1).trim();
    }

    /** 界面显示名：分区大厅统一显示为「大厅」，避免编号挤占按钮宽度。 */
    public static String regionDisplayName(String region) {
        return isHallRegion(region) ? HALL_REGION : region;
    }

    /** 站名里可识别的站码：CK-02 / CE-13 / CH-01 这类。 */
    public static String stationCode(String stationName) {
        if (stationName == null || stationName.isBlank())
            return "";
        Matcher matcher = STATION_CODE.matcher(stationName);
        return matcher.find() ? matcher.group() : "";
    }

    /** 站码前面的字母，例如 CK-02 → CK。 */
    public static String stationPrefix(String stationName) {
        List<String> prefixes = stationPrefixes(stationName);
        return prefixes.isEmpty() ? "" : prefixes.get(0);
    }

    /** 组合站码里的全部前缀，例如 CW-08/SC-01 → [CW, SC]。 */
    public static List<String> stationPrefixes(String stationName) {
        String code = stationCode(stationName);
        if (code.isEmpty())
            return List.of();
        List<String> result = new ArrayList<>();
        for (String segment : code.split("/")) {
            String trimmed = segment.trim();
            if (trimmed.isEmpty())
                continue;
            int dash = trimmed.indexOf('-');
            String prefix = dash > 0 ? trimmed.substring(0, dash) : trimmed;
            if (!prefix.isEmpty() && !result.contains(prefix))
                result.add(prefix);
        }
        return result;
    }

    /** 站名 → 中文站名；找不到映射时返回原名。 */
    public static String chineseName(String stationName) {
        if (stationName == null || stationName.isBlank())
            return "";
        ensureLoaded();
        String code = stationCode(stationName);
        if (!code.isEmpty()) {
            String remote = RemoteNameMapManager.stationChineseName(code);
            if (remote != null && !remote.isBlank())
                return remote;
            String mapped = stationNames.get(code.toLowerCase(Locale.ROOT));
            if (mapped != null && !mapped.isBlank())
                return mapped;
        }
        // 组合站码（CW-08/SC-01）：逐个分段尝试
        if (code.contains("/")) {
            for (String segment : code.split("/")) {
                String part = segment.trim();
                if (part.isEmpty())
                    continue;
                String partRemote = RemoteNameMapManager.stationChineseName(part);
                if (partRemote != null && !partRemote.isBlank())
                    return partRemote;
                String partMapped = stationNames.get(part.toLowerCase(Locale.ROOT));
                if (partMapped != null && !partMapped.isBlank())
                    return partMapped;
            }
        }
        return stationName.trim();
    }

    /** 站台号：取站名/站码里最后一段数字；取不到时返回空串。 */
    public static String platformFor(String stationName) {
        if (stationName == null || stationName.isBlank())
            return "";
        Matcher matcher = TRAILING_NUMBER.matcher(stationName);
        if (!matcher.find())
            return "";
        String digits = matcher.group(1).replaceFirst("^0+(?!$)", "");
        return digits;
    }

    /** 按站码前缀查线路名；找不到返回空串。 */
    public static String lineNameForPrefix(String prefix) {
        if (prefix == null || prefix.isBlank())
            return "";
        ensureLoaded();
        String remote = RemoteNameMapManager.lineChineseName(prefix);
        if (remote != null && !remote.isBlank())
            return remote;
        return lineNames.getOrDefault(prefix.toLowerCase(Locale.ROOT), "");
    }

    /** 按完整站码查线路名（line.txt 里直接写了站码的情况）；找不到返回空串。 */
    public static String lineNameForStation(String stationName) {
        String code = stationCode(stationName);
        if (code.isEmpty())
            return "";
        ensureLoaded();
        String remote = RemoteNameMapManager.lineChineseName(code);
        if (remote != null && !remote.isBlank())
            return remote;
        return lineNames.getOrDefault(code.toLowerCase(Locale.ROOT), "");
    }

    /** line.txt / LineNam.txt 里配置的全部线路名（去重、排序），供晚点广播下拉使用。 */
    public static List<String> lineDisplayNames() {
        ensureLoaded();
        List<String> names = new ArrayList<>(lineDisplayNames);
        for (String name : RemoteNameMapManager.lineChineseNames()) {
            if (!names.contains(name))
                names.add(name);
        }
        names.sort(String.CASE_INSENSITIVE_ORDER);
        return List.copyOf(names);
    }

    /**
     * 根据一列车途经的所有站点推断线路：取出现次数最多的站码前缀，
     * 查不到时再尝试按完整站码匹配。
     */
    public static String resolveLineName(Iterable<String> stops) {
        String code = resolveLineCode(stops);
        if (code.isEmpty())
            return "";
        String name = lineNameForPrefix(code);
        if (!name.isEmpty())
            return name;
        for (String stop : stops) {
            String direct = lineNameForStation(stop);
            if (!direct.isEmpty())
                return direct;
        }
        return "";
    }

    /** 推断线路的音频编号（站码前缀，如 SC）；用于模板里的 {@code ch-{line}} 音频。 */
    public static String resolveLineCode(Iterable<String> stops) {
        if (stops == null)
            return "";
        ensureLoaded();
        Map<String, Integer> prefixCounts = new LinkedHashMap<>();
        for (String stop : stops) {
            if (stop == null || stop.isBlank())
                continue;
            for (String prefix : stationPrefixes(stop))
                prefixCounts.merge(prefix.toLowerCase(Locale.ROOT), 1, Integer::sum);
        }
        String best = "";
        int bestCount = 0;
        for (Map.Entry<String, Integer> entry : prefixCounts.entrySet()) {
            if (entry.getValue() > bestCount) {
                bestCount = entry.getValue();
                best = entry.getKey();
            }
        }
        return best.toUpperCase(Locale.ROOT);
    }

    /** 中文线路名 → 音频编号（例如 穹镜线 → SC）。 */
    public static String lineCodeForName(String displayName) {
        if (displayName == null || displayName.isBlank())
            return "";
        ensureLoaded();
        String remote = RemoteNameMapManager.lineCodeForName(displayName);
        if (!remote.isBlank())
            return remote;
        for (Map.Entry<String, String> entry : lineNames.entrySet()) {
            if (displayName.trim().equalsIgnoreCase(entry.getValue()))
                return entry.getKey().toUpperCase(Locale.ROOT);
        }
        return "";
    }

    /** 站点列表被修改后强制刷新（例如管理员执行重载）。 */
    public static synchronized void invalidate() {
        lastStamp = -1L;
        lastCheck = 0L;
    }

    private static synchronized void ensureLoaded() {
        long now = System.currentTimeMillis();
        if (now - lastCheck < RELOAD_INTERVAL_MS)
            return;
        lastCheck = now;

        List<Path> stationFiles = candidates("StaNam.txt", "list.txt");
        List<Path> lineFiles = candidates("LineNam.txt", "line.txt");
        long stamp = 0L;
        for (Path path : stationFiles)
            stamp = Math.max(stamp, lastModified(path));
        for (Path path : lineFiles)
            stamp = Math.max(stamp, lastModified(path));
        if (stamp == lastStamp)
            return;
        lastStamp = stamp;

        Map<String, String> parsedStations = new HashMap<>();
        for (Path path : stationFiles)
            parseFile(path, parsedStations, false);
        Map<String, String> parsedLines = new HashMap<>();
        for (Path path : lineFiles)
            parseFile(path, parsedLines, true);

        stationNames = Map.copyOf(parsedStations);
        lineNames = Map.copyOf(parsedLines);
        List<String> names = new ArrayList<>();
        for (String value : parsedLines.values()) {
            if (!value.isBlank() && !names.contains(value))
                names.add(value);
        }
        names.sort(String.CASE_INSENSITIVE_ORDER);
        lineDisplayNames = List.copyOf(names);
        LOGGER.debug("Loaded station directory: stations={} lines={}", stationNames.size(), lineNames.size());
    }

    private static List<Path> candidates(String... fileNames) {
        List<Path> result = new ArrayList<>();
        Path configBase = FMLPaths.CONFIGDIR.get().resolve(TrainBroadcast.MODID);
        for (String fileName : fileNames) {
            addIfExists(result, configBase.resolve(fileName));
            addIfExists(result, configBase.resolve("Configuration").resolve(fileName));
            addIfExists(result, FMLPaths.GAMEDIR.get().resolve("Configuration").resolve(fileName));
            addIfExists(result, FMLPaths.GAMEDIR.get().resolve(fileName));
        }
        return result;
    }

    private static void addIfExists(List<Path> paths, Path path) {
        if (Files.isRegularFile(path) && !paths.contains(path))
            paths.add(path);
    }

    private static long lastModified(Path path) {
        try {
            return Files.getLastModifiedTime(path).toMillis();
        } catch (IOException e) {
            return 0L;
        }
    }

    private static void parseFile(Path path, Map<String, String> out, boolean lineFile) {
        try {
            for (String raw : Files.readAllLines(path, StandardCharsets.UTF_8)) {
                String line = raw.trim();
                if (line.isEmpty() || line.startsWith("#") || line.startsWith("//"))
                    continue;
                int split = separatorIndex(line);
                if (split < 0)
                    continue;
                String left = line.substring(0, split).trim();
                String right = firstField(line.substring(split).replaceFirst("^[=:|：\\s]+", ""));
                if (left.isEmpty() || right.isEmpty())
                    continue;
                // 音频映射（CK-01==ch-CK-01.wav,...）没有中文名，跳过
                if (!lineFile && (right.contains(".wav") || right.startsWith("ch-") || right.startsWith("en-")))
                    continue;
                for (String token : left.split("[,/，、\\s]+")) {
                    String key = token.trim();
                    if (key.isEmpty())
                        continue;
                    if (lineFile) {
                        String prefix = key.contains("-") ? key.substring(0, key.indexOf('-')) : key;
                        if (!prefix.isEmpty())
                            out.putIfAbsent(prefix.toLowerCase(Locale.ROOT), right);
                    } else {
                        out.putIfAbsent(key.toLowerCase(Locale.ROOT), right);
                    }
                }
            }
        } catch (IOException e) {
            LOGGER.debug("Failed to read station directory file {}", path, e);
        }
    }

    /**
     * 取名称字段：兼容 CODE==中文==英文、CODE==中文|英文、CODE,中文,英文 等写法，
     * 统一返回第一部分（中文名）。
     */
    private static String firstField(String value) {
        String rest = value == null ? "" : value.trim();
        int cut = rest.length();
        for (String sep : new String[]{"==", "|", ",", "\t"}) {
            int idx = rest.indexOf(sep);
            if (idx >= 0 && idx < cut)
                cut = idx;
        }
        return rest.substring(0, cut).trim();
    }

    /** 返回分隔符的结束位置；优先识别 ==，其次 = : ： | Tab，最后退回首个空格。 */
    private static int separatorIndex(String line) {
        int best = -1;
        for (String sep : new String[]{"==", "=", ":", "：", "|", "\t"}) {
            int idx = line.indexOf(sep);
            if (idx > 0 && (best < 0 || idx < best))
                best = idx;
        }
        if (best < 0) {
            int idx = line.indexOf(' ');
            if (idx > 0)
                best = idx;
        }
        return best;
    }

    private StationDirectory() {
    }
}
