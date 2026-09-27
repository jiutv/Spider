package com.github.catvod.spider;

import android.content.Context;
import android.text.TextUtils;

import com.github.catvod.bean.Class;
import com.github.catvod.bean.Filter;
import com.github.catvod.bean.Result;
import com.github.catvod.bean.Vod;
import com.github.catvod.crawler.Spider;
import com.github.catvod.net.OkHttp;
import com.github.catvod.utils.Json;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.net.URI;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 电影天堂采集站爬虫 (caiji.dyttzyapi.com)
 * 基于 MacCMS 标准采集 API
 *
 * 分类结构:
 *  大分类 (顶 tab)            小分类 (筛选)
 *   1 电影片          →       6 动作片 / 7 喜剧片 / 8 爱情片 / 9 科幻片 / 10 恐怖片 /
 *                             11 剧情片 / 12 战争片 / 20 记录片 / 34 伦理片 / 37 动画片
 *   2 连续剧          →      13 国产剧 / 14 香港剧 / 15 韩国剧 / 16 欧美剧 / 21 台湾剧 /
 *                             22 日本剧 / 23 海外剧 / 24 泰国剧
 *   3 综艺片          →      25 大陆综艺 / 26 港台综艺 / 27 日韩综艺 / 28 欧美综艺
 *   4 动漫片          →      29 国产动漫 / 30 日韩动漫 / 31 欧美动漫 / 32 港台动漫 / 33 海外动漫
 *  36 短剧 (提升)       (无子分类, 直接取 t=36)
 *
 * 注意: MacCMS API 父级 type_id 返回空数据, 必须传子分类 type_id 才能取到列表
 */
public class Dyttzy extends Spider {

    private static final String API_URL = "https://caiji.dyttzyapi.com/api.php/provide/vod/at/json/";
    private static final Map<String, String> HEADER = new HashMap<>();

    static {
        HEADER.put("User-Agent", "Mozilla/5.0 (Linux; Android 10) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36");
        HEADER.put("Referer", "https://caiji.dyttzyapi.com/");
    }

    // ---------- 分类缓存 ----------
    /** 所有原始分类 JSON */
    private List<JsonObject> rawClassCache = null;
    /** 大分类列表 (给顶 tab 用) */
    private List<Class> topClassCache = null;
    /** 子分类筛选器 (给 filters 用) */
    private LinkedHashMap<String, List<Filter>> filterCache = null;
    /** 父级 → 第一个子分类 ID 的映射 */
    private Map<String, String> firstChildMapCache = null;

    /** 强制提升为大分类的 type_id (原挂在 type_pid 下, 独立成顶 tab) */
    private static final Set<String> TOP_LEVEL_OVERRIDE = new HashSet<>(Arrays.asList("36"));

    @Override
    public void init(Context context, String extend) throws Exception {
        if (!TextUtils.isEmpty(extend)) {
            JsonObject ext = Json.safeObject(extend);
            if (ext.has("header")) {
                for (Map.Entry<String, JsonElement> e : ext.getAsJsonObject("header").entrySet()) {
                    HEADER.put(e.getKey(), e.getValue().getAsString());
                }
            }
        }
    }

    // ==================== 首页 ====================

    @Override
    public String homeContent(boolean filter) throws Exception {
        initClassCache();

        JsonObject data = requestApi("ac=list&pg=1");
        List<Vod> list = parseVodList(data);

        return Result.string(topClassCache, list, filterCache);
    }

    // ==================== 分类列表 ====================

    @Override
    public String categoryContent(String tid, String pg, boolean filter, HashMap<String, String> extend) throws Exception {
        initClassCache();

        // 解析最终使用的 type_id
        String realTid = resolveTid(tid, extend);

        StringBuilder params = new StringBuilder();
        params.append("ac=list");
        if (!TextUtils.isEmpty(realTid)) {
            params.append("&t=").append(realTid);
        }
        params.append("&pg=").append(pg);

        // extend 里剩余的参数拼到 URL (MacCMS 标准筛选: year, area, h 等)
        if (extend != null) {
            for (Map.Entry<String, String> e : extend.entrySet()) {
                // "t" 已经用 realTid 处理过了, 跳过
                if ("t".equals(e.getKey())) continue;
                params.append("&").append(e.getKey()).append("=").append(e.getValue());
            }
        }

        JsonObject data = requestApi(params.toString());
        List<Vod> list = parseVodList(data);

        int page = Integer.parseInt(pg);
        int pagecount = parseInt(data, "pagecount");
        int limit = parseInt(data, "limit");
        int total = parseInt(data, "total");
        if (limit <= 0) limit = 20;
        if (pagecount <= 0 && total > 0) pagecount = (int) Math.ceil(total / (double) limit);

        return Result.get().vod(list).page(page, pagecount, limit, total).string();
    }

    /**
     * 解析真正传给 MacCMS 的 type_id
     * 优先级: extend.t > 当前 tid (如果已经是子级) > 找第一个子分类
     */
    private String resolveTid(String tid, HashMap<String, String> extend) {
        // 1. 筛选器显式选了子分类 → extend.t 就是子 type_id, 直接用
        if (extend != null && extend.containsKey("t") && !TextUtils.isEmpty(extend.get("t"))) {
            return extend.get("t");
        }
        // 2. tid 是父级 tab → 转到第一个子分类 (否则 MacCMS 父级返回空)
        if (!TextUtils.isEmpty(tid) && firstChildMapCache.containsKey(tid)) {
            return firstChildMapCache.get(tid);
        }
        // 3. 兜底: 原 tid 本身
        return tid;
    }

    // ==================== 详情页 ====================

    @Override
    public String detailContent(List<String> ids) throws Exception {
        if (ids == null || ids.isEmpty()) return Result.error("缺少视频ID");

        String vodId = ids.get(0);
        JsonObject data = requestApi("ac=detail&ids=" + vodId);
        JsonArray list = data.has("list") ? data.getAsJsonArray("list") : null;
        if (list == null || list.size() == 0) return Result.error("未找到视频");

        return Result.string(buildVodFromDetail(list.get(0).getAsJsonObject()));
    }

    // ==================== 搜索 ====================

    @Override
    public String searchContent(String key, boolean quick) throws Exception {
        return searchContent(key, quick, "1");
    }

    @Override
    public String searchContent(String key, boolean quick, String pg) throws Exception {
        if (TextUtils.isEmpty(key)) return Result.error("关键词不能为空");

        JsonObject data = requestApi("ac=list&wd=" + key + "&pg=" + pg);
        List<Vod> list = parseVodList(data);

        int page = Integer.parseInt(pg);
        int pagecount = parseInt(data, "pagecount");
        int limit = parseInt(data, "limit");
        int total = parseInt(data, "total");
        if (limit <= 0) limit = 20;
        if (pagecount <= 0 && total > 0) pagecount = (int) Math.ceil(total / (double) limit);

        return Result.get().vod(list).page(page, pagecount, limit, total).string();
    }

    // ==================== 播放解析 ====================

    /** 解析页里找 m3u8 的正则 (绝对 or 相对) */
    private static final Pattern PATTERN_M3U8_ABS = Pattern.compile("https?://[^\"'\\s<>]+\\.m3u8[^\"'\\s<>]*");
    private static final Pattern PATTERN_M3U8_REL = Pattern.compile("([\"'/][^\"'\\s<>]+\\.m3u8[^\"'\\s<>]*)");

    @Override
    public String playerContent(String flag, String id, List<String> vipFlags) throws Exception {
        String url = id;
        if (TextUtils.isEmpty(url)) return Result.error("空URL");

        // 兼容域名替换
        url = url.replace("vip.dytt-watch.com", "vip.dytt-broadcast.com")
                .replace("vod.dyttjiexi.com/?url=", "");

        // 1) 已经是直链 (m3u8 / mp4 / flv / mpd) → 直接返回
        if (isDirectMediaUrl(url)) {
            return Result.get().url(url).m3u8().string();
        }

        // 2) HTML 解析页 → 再请求一次, 提取 m3u8 真链
        String html = OkHttp.string(url, HEADER);
        if (TextUtils.isEmpty(html)) return Result.error("解析页无响应");

        // 先找绝对 URL
        Matcher abs = PATTERN_M3U8_ABS.matcher(html);
        if (abs.find()) {
            return Result.get().url(abs.group(0)).m3u8().string();
        }
        // 再找相对路径, 拼回绝对 URL
        Matcher rel = PATTERN_M3U8_REL.matcher(html);
        if (rel.find()) {
            String relPath = rel.group(1);
            if (relPath.startsWith("//")) {
                return Result.get().url("https:" + relPath).m3u8().string();
            }
            String absUrl = buildAbsoluteUrl(url, relPath);
            return Result.get().url(absUrl).m3u8().string();
        }
        return Result.error("解析页内未找到 m3u8");
    }

    private boolean isDirectMediaUrl(String url) {
        String lower = url.toLowerCase();
        return lower.contains(".m3u8") || lower.contains(".mp4") || lower.contains(".flv") || lower.contains(".mpd");
    }

    private String buildAbsoluteUrl(String base, String rel) {
        if (rel.startsWith("http")) return rel;
        try {
            URI b = URI.create(base);
            String host = b.getScheme() + "://" + b.getHost() + (b.getPort() > 0 ? ":" + b.getPort() : "");
            if (rel.startsWith("/")) return host + rel;
            String path = b.getPath();
            int slash = path.lastIndexOf('/');
            String dir = slash >= 0 ? path.substring(0, slash + 1) : "/";
            return host + dir + rel;
        } catch (Exception e) {
            return base + rel;
        }
    }

    // ==================== 分类缓存构建 ====================

    private void initClassCache() {
        if (rawClassCache != null) return;
        try {
            JsonObject data = requestApi("ac=list&pg=1");
            if (!data.has("class") || data.getAsJsonArray("class") == null) return;

            JsonArray classArr = data.getAsJsonArray("class");
            rawClassCache = new ArrayList<>();
            for (JsonElement e : classArr) {
                rawClassCache.add(e.getAsJsonObject());
            }

            // 构建顶 tab + 同时收集每个大分类的子分类列表
            // childMap: 父级 tid → 子分类 (tid, name) 列表
            Map<String, List<String[]>> childMap = new HashMap<>();
            topClassCache = new ArrayList<>();
            for (JsonObject c : rawClassCache) {
                String typeId = getStr(c, "type_id");
                String typePid = getStr(c, "type_pid");
                boolean isTop = "0".equals(typePid) || TOP_LEVEL_OVERRIDE.contains(typeId);
                if (isTop) {
                    topClassCache.add(new Class(typeId, getStr(c, "type_name")));
                    childMap.put(typeId, new ArrayList<>());
                }
            }
            for (JsonObject c : rawClassCache) {
                String typeId = getStr(c, "type_id");
                String typePid = getStr(c, "type_pid");
                boolean isTop = "0".equals(typePid) || TOP_LEVEL_OVERRIDE.contains(typeId);
                if (!isTop && childMap.containsKey(typePid)) {
                    childMap.get(typePid).add(new String[]{typeId, getStr(c, "type_name")});
                }
            }

            // 构建 filters: key=大分类 tid, value=该分类下的子分类 Filter
            // CatVod 引擎点哪个 tab 就去 filters.get(tid) 拿筛选器 → 不嵌套了
            LinkedHashMap<String, List<Filter>> filters = new LinkedHashMap<>();
            firstChildMapCache = new HashMap<>();
            for (Class top : topClassCache) {
                String tid = top.getTypeId();
                List<String[]> children = childMap.get(tid);
                if (children == null || children.isEmpty()) {
                    filters.put(tid, new ArrayList<>());
                    continue;
                }
                List<Filter.Value> values = new ArrayList<>();
                values.add(new Filter.Value("全部", ""));
                for (String[] child : children) {
                    values.add(new Filter.Value(child[1], child[0]));
                }
                filters.put(tid, Arrays.asList(new Filter("t", "子分类", values)));
                firstChildMapCache.put(tid, children.get(0)[0]);
            }
            filterCache = filters;
        } catch (Exception e) {
            // ignore
        }
    }

    // ==================== 解析工具 ====================

    private List<Vod> parseVodList(JsonObject data) {
        List<Vod> list = new ArrayList<>();
        if (data == null || !data.has("list")) return list;
        JsonArray arr = data.getAsJsonArray("list");
        if (arr == null) return list;

        for (JsonElement e : arr) {
            JsonObject item = e.getAsJsonObject();
            Vod vod = new Vod();
            vod.setVodId(getStr(item, "vod_id"));
            vod.setVodName(getStr(item, "vod_name"));
            vod.setTypeName(getStr(item, "type_name"));
            vod.setVodRemarks(getStr(item, "vod_remarks"));
            if (item.has("vod_pic") && !getStr(item, "vod_pic").isEmpty()) {
                vod.setVodPic(getStr(item, "vod_pic"));
            }
            list.add(vod);
        }
        return list;
    }

    private Vod buildVodFromDetail(JsonObject item) {
        Vod vod = new Vod();
        vod.setVodId(getStr(item, "vod_id"));
        vod.setVodName(getStr(item, "vod_name"));
        vod.setVodPic(getStr(item, "vod_pic"));
        vod.setTypeName(getStr(item, "type_name"));
        vod.setVodYear(getStr(item, "vod_year"));
        vod.setVodArea(getStr(item, "vod_area"));
        vod.setVodActor(getStr(item, "vod_actor"));
        vod.setVodDirector(getStr(item, "vod_director"));
        vod.setVodRemarks(getStr(item, "vod_remarks"));
        String content = getStr(item, "vod_content");
        if (TextUtils.isEmpty(content)) content = getStr(item, "vod_blurb");
        vod.setVodContent(content.replaceAll("<[^>]+>", "").trim());
        vod.setVodPlayFrom(getStr(item, "vod_play_from"));
        vod.setVodPlayUrl(getStr(item, "vod_play_url"));
        return vod;
    }

    // ==================== HTTP ====================

    private JsonObject requestApi(String params) {
        String url = API_URL + "?" + params;
        String html = OkHttp.string(url, HEADER);
        if (TextUtils.isEmpty(html)) return new JsonObject();
        try {
            return Json.safeObject(html);
        } catch (Exception e) {
            return new JsonObject();
        }
    }

    // ==================== 小工具 ====================

    private static String getStr(JsonObject obj, String key) {
        if (obj == null || !obj.has(key) || obj.get(key).isJsonNull()) return "";
        JsonElement el = obj.get(key);
        try {
            if (el.isJsonPrimitive()) return el.getAsString();
            return el.toString();
        } catch (Exception e) {
            return "";
        }
    }

    private static int parseInt(JsonObject obj, String key) {
        if (obj == null || !obj.has(key) || obj.get(key).isJsonNull()) return 0;
        try {
            return Integer.parseInt(obj.get(key).getAsString().trim());
        } catch (Exception e) {
            try { return obj.get(key).getAsInt(); } catch (Exception ex) { return 0; }
        }
    }
}
