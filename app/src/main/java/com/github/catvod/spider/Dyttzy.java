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
 */
public class Dyttzy extends Spider {

    private static final String SITE_URL = "https://caiji.dyttzyapi.com";
    private static final String API_URL = SITE_URL + "/api.php/provide/vod/at/json/";
    private static final Map<String, String> HEADER = new HashMap<>();

    static {
        HEADER.put("User-Agent", "Mozilla/5.0 (Linux; Android 10) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36");
        HEADER.put("Referer", SITE_URL + "/");
    }

    // ---------- 分类缓存 ----------
    private List<JsonObject> rawClassCache = null;
    private List<Class> topClassCache = null;
    private LinkedHashMap<String, List<Filter>> filterCache = null;
    private Map<String, String> firstChildMapCache = null;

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
        VodListBundle bundle = parseVodList(data);

        // 从首页 HTML 补图片 (MacCMS API 不返回 vod_pic, 拉前 3 页累计覆盖)
        fillPicsFromHtml(bundle.idMap, SITE_URL + "/index.php/index/index/page/");

        return Result.string(topClassCache, bundle.list, filterCache);
    }

    // ==================== 分类列表 ====================

    @Override
    public String categoryContent(String tid, String pg, boolean filter, HashMap<String, String> extend) throws Exception {
        initClassCache();

        String realTid = resolveTid(tid, extend);

        StringBuilder params = new StringBuilder();
        params.append("ac=list");
        if (!TextUtils.isEmpty(realTid)) {
            params.append("&t=").append(realTid);
        }
        params.append("&pg=").append(pg);
        if (extend != null) {
            for (Map.Entry<String, String> e : extend.entrySet()) {
                if ("t".equals(e.getKey())) continue;
                params.append("&").append(e.getKey()).append("=").append(e.getValue());
            }
        }

        JsonObject data = requestApi(params.toString());
        VodListBundle bundle = parseVodList(data);

        // 从分类页 HTML 补图片 (拉多页累计覆盖 API 分页错位)
        if (!TextUtils.isEmpty(realTid)) {
            String htmlBase = SITE_URL + "/index.php/vod/type/id/" + realTid + "/page/";
            fillPicsFromHtml(bundle.idMap, htmlBase);
        }

        int page = Integer.parseInt(pg);
        int pagecount = parseInt(data, "pagecount");
        int limit = parseInt(data, "limit");
        int total = parseInt(data, "total");
        if (limit <= 0) limit = 20;
        if (pagecount <= 0 && total > 0) pagecount = (int) Math.ceil(total / (double) limit);

        return Result.get().vod(bundle.list).page(page, pagecount, limit, total).string();
    }

    private String resolveTid(String tid, HashMap<String, String> extend) {
        if (extend != null && extend.containsKey("t") && !TextUtils.isEmpty(extend.get("t"))) {
            return extend.get("t");
        }
        if (!TextUtils.isEmpty(tid) && firstChildMapCache.containsKey(tid)) {
            return firstChildMapCache.get(tid);
        }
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
        VodListBundle bundle = parseVodList(data);

        int page = Integer.parseInt(pg);
        int pagecount = parseInt(data, "pagecount");
        int limit = parseInt(data, "limit");
        int total = parseInt(data, "total");
        if (limit <= 0) limit = 20;
        if (pagecount <= 0 && total > 0) pagecount = (int) Math.ceil(total / (double) limit);

        return Result.get().vod(bundle.list).page(page, pagecount, limit, total).string();
    }

    // ==================== 播放解析 ====================

    private static final Pattern PATTERN_M3U8_ABS = Pattern.compile("https?://[^\"'\\s<>]+\\.m3u8[^\"'\\s<>]*");
    private static final Pattern PATTERN_M3U8_REL = Pattern.compile("([\"'/][^\"'\\s<>]+\\.m3u8[^\"'\\s<>]*)");

    @Override
    public String playerContent(String flag, String id, List<String> vipFlags) throws Exception {
        String url = id;
        if (TextUtils.isEmpty(url)) return Result.error("空URL");

        url = url.replace("vip.dytt-watch.com", "vip.dytt-broadcast.com")
                .replace("vod.dyttjiexi.com/?url=", "");

        // 收集播放器要用到的 header (防盗链)
        String playHost = extractHost(url);
        Map<String, String> playerHeader = new HashMap<>(HEADER);
        playerHeader.put("Origin", playHost);
        playerHeader.put("Referer", playHost + "/");

        // 1) 已经是直链 → 直接返回 + 加 header 给播放器
        if (isDirectMediaUrl(url)) {
            return Result.get().url(url).header(playerHeader).m3u8().string();
        }

        // 2) HTML 解析页 → GET 一次提取真链
        String html = OkHttp.string(url, HEADER);
        if (TextUtils.isEmpty(html)) return Result.error("解析页无响应");

        // 先找绝对 URL
        Matcher abs = PATTERN_M3U8_ABS.matcher(html);
        if (abs.find()) {
            String realUrl = abs.group(0);
            String realHost = extractHost(realUrl);
            Map<String, String> hdrs = new HashMap<>(HEADER);
            hdrs.put("Origin", realHost);
            hdrs.put("Referer", realHost + "/");
            return Result.get().url(realUrl).header(hdrs).m3u8().string();
        }
        // 再找相对路径, 拼回绝对 URL
        Matcher rel = PATTERN_M3U8_REL.matcher(html);
        if (rel.find()) {
            String relPath = rel.group(1);
            String absUrl;
            if (relPath.startsWith("//")) {
                absUrl = "https:" + relPath;
            } else {
                absUrl = buildAbsoluteUrl(url, relPath);
            }
            String realHost = extractHost(absUrl);
            Map<String, String> hdrs = new HashMap<>(HEADER);
            hdrs.put("Origin", realHost);
            hdrs.put("Referer", realHost + "/");
            return Result.get().url(absUrl).header(hdrs).m3u8().string();
        }
        return Result.error("解析页内未找到 m3u8");
    }

    private boolean isDirectMediaUrl(String url) {
        String lower = url.toLowerCase();
        return lower.contains(".m3u8") || lower.contains(".mp4") || lower.contains(".flv") || lower.contains(".mpd");
    }

    private String extractHost(String url) {
        try {
            URI u = URI.create(url);
            return u.getScheme() + "://" + u.getHost();
        } catch (Exception e) {
            return url;
        }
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

    // ==================== 图片补全 ====================

    /**
     * MacCMS 采集 API 的 list 接口不返回 vod_pic (防爬),
     * 但网站 HTML 的表格行 <th scope="row"> 里同时有 vod_id 和 <img src="pic">.
     * 传入的 idMap 是 parseVodList 在解析时用 JSON 字段 "vod_id" 当 key 构建的,
     * 这样全程不依赖 Vod 类的 getter (Vod 字段全是 private).
     */
    private static final Pattern PATTERN_ROW = Pattern.compile("<th\\s+scope=\"row\"[^>]*>(.*?)</th>", Pattern.DOTALL);
    private static final Pattern PATTERN_VOD_ID_IN_ROW = Pattern.compile("detail/id/(\\d+)");
    private static final Pattern PATTERN_IMG_IN_ROW = Pattern.compile("<img[^>]+src=\"([^\"]+)\"");
    private static final int MAX_HTML_PAGES = 3;

    private void fillPicsFromHtml(Map<String, Vod> idMap, String htmlBase) {
        if (idMap == null || idMap.isEmpty() || TextUtils.isEmpty(htmlBase)) return;
        try {
            // 循环请求前 N 页 HTML, 累计建 vod_id → pic 映射
            for (int i = 1; i <= MAX_HTML_PAGES; i++) {
                String url = htmlBase + i + ".html";
                try {
                    String html = OkHttp.string(url, HEADER);
                    if (TextUtils.isEmpty(html)) continue;
                    Matcher rowMatcher = PATTERN_ROW.matcher(html);
                    while (rowMatcher.find()) {
                        String row = rowMatcher.group(1);
                        Matcher idM = PATTERN_VOD_ID_IN_ROW.matcher(row);
                        if (!idM.find()) continue;
                        Matcher imgM = PATTERN_IMG_IN_ROW.matcher(row);
                        if (!imgM.find()) continue;
                        String vodId = idM.group(1);
                        Vod target = idMap.get(vodId);
                        if (target != null) {
                            target.setVodPic(imgM.group(1));
                        }
                    }
                } catch (Exception ignored) {}
            }
        } catch (Exception e) {
            // ignore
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
        }
    }

    // ==================== 解析工具 ====================

    /** parseVodList 返回值: list 给 Result, idMap 给 fillPicsFromHtml 按 vod_id 精准命中 */
    private static class VodListBundle {
        final List<Vod> list;
        final Map<String, Vod> idMap;
        VodListBundle(List<Vod> list, Map<String, Vod> idMap) {
            this.list = list;
            this.idMap = idMap;
        }
    }

    private VodListBundle parseVodList(JsonObject data) {
        List<Vod> list = new ArrayList<>();
        Map<String, Vod> idMap = new HashMap<>();
        if (data == null || !data.has("list")) return new VodListBundle(list, idMap);
        JsonArray arr = data.getAsJsonArray("list");
        if (arr == null) return new VodListBundle(list, idMap);

        for (JsonElement e : arr) {
            JsonObject item = e.getAsJsonObject();
            Vod vod = new Vod();
            String vodId = getStr(item, "vod_id");
            vod.setVodId(vodId);
            vod.setVodName(getStr(item, "vod_name"));
            vod.setTypeName(getStr(item, "type_name"));
            vod.setVodRemarks(getStr(item, "vod_remarks"));
            if (item.has("vod_pic") && !getStr(item, "vod_pic").isEmpty()) {
                vod.setVodPic(getStr(item, "vod_pic"));
            }
            list.add(vod);
            // 用 JSON 原始字段 "vod_id" 建 Map → 不依赖 Vod 的 getter
            if (!TextUtils.isEmpty(vodId)) {
                idMap.put(vodId, vod);
            }
        }
        return new VodListBundle(list, idMap);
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
