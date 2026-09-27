package com.github.catvod.spider;

import android.content.Context;
import android.text.TextUtils;

import com.github.catvod.bean.Class;
import com.github.catvod.bean.Result;
import com.github.catvod.bean.Vod;
import com.github.catvod.crawler.Spider;
import com.github.catvod.net.OkHttp;
import com.github.catvod.utils.Json;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 电影天堂采集站爬虫 (caiji.dyttzyapi.com)
 * 基于 MacCMS 标准采集API实现
 *
 * API 说明:
 * - 基础URL: https://caiji.dyttzyapi.com/api.php/provide/vod/at/json/
 * - 获取分类: ?ac=list
 * - 分类列表: ?ac=list&t={type_id}&pg={page}
 * - 详情:     ?ac=detail&ids={vod_id}
 * - 搜索:     ?ac=list&wd={keyword}&pg={page}
 *
 * 支持功能:
 * - 首页推荐 (homeContent)
 * - 大分类 + 小分类 (分类嵌套)
 * - 分类分页列表 (categoryContent)
 * - 详情页信息 (detailContent)
 * - 多播放线路解析 (vod_play_from / vod_play_url)
 * - 关键词搜索 + 搜索分页 (searchContent)
 */
public class Dyttzy extends Spider {

    private static final String API_URL = "https://caiji.dyttzyapi.com/api.php/provide/vod/at/json/";
    private static final Map<String, String> HEADER = new HashMap<>();

    static {
        HEADER.put("User-Agent", "Mozilla/5.0 (Linux; Android 10) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36");
        HEADER.put("Referer", "https://caiji.dyttzyapi.com/");
    }

    /** 分类缓存, 避免每次都请求 */
    private List<Class> classCache = null;

    @Override
    public void init(Context context, String extend) throws Exception {
        // 预留: 可通过 extend 配置备用域名 / UA / 分类映射等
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
        // 1. 获取分类 (大分类 + 小分类)
        List<Class> classes = getClasses();

        // 2. 首页推荐视频 (取最新列表第一页)
        JsonObject data = requestApi("ac=list&pg=1");
        List<Vod> list = parseVodList(data);

        // 3. 解析分页信息
        int page = 1, pagecount = parseInt(data, "pagecount"), limit = parseInt(data, "limit"), total = parseInt(data, "total");

        return Result.string(classes, list);
    }

    // ==================== 分类列表 ====================

    @Override
    public String categoryContent(String tid, String pg, boolean filter, HashMap<String, String> extend) throws Exception {
        // 构造请求参数
        StringBuilder params = new StringBuilder();
        params.append("ac=list");
        if (!TextUtils.isEmpty(tid) && !"0".equals(tid)) {
            params.append("&t=").append(tid);
        }
        params.append("&pg=").append(pg);

        // 支持扩展筛选参数 (排序 / 时间 / 年份 / 地区等, MacCMS标准)
        if (extend != null) {
            for (Map.Entry<String, String> e : extend.entrySet()) {
                params.append("&").append(e.getKey()).append("=").append(e.getValue());
            }
        }

        JsonObject data = requestApi(params.toString());
        List<Vod> list = parseVodList(data);

        int page = parseInt(data, "pagecount") > 0 ? Integer.parseInt(pg) : 1;
        int pagecount = parseInt(data, "pagecount");
        int limit = parseInt(data, "limit");
        int total = parseInt(data, "total");
        if (limit <= 0) limit = 20;
        if (pagecount <= 0 && total > 0) pagecount = (int) Math.ceil(total / (double) limit);

        return Result.get().vod(list).page(page, pagecount, limit, total).string();
    }

    // ==================== 详情页 ====================

    @Override
    public String detailContent(List<String> ids) throws Exception {
        if (ids == null || ids.isEmpty()) return Result.error("缺少视频ID");

        String vodId = ids.get(0);
        JsonObject data = requestApi("ac=detail&ids=" + vodId);
        JsonArray list = data.has("list") ? data.getAsJsonArray("list") : null;
        if (list == null || list.size() == 0) return Result.error("未找到视频");

        JsonObject item = list.get(0).getAsJsonObject();
        Vod vod = buildVodFromDetail(item);

        return Result.string(vod);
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

        int page = parseInt(data, "pagecount") > 0 ? Integer.parseInt(pg) : 1;
        int pagecount = parseInt(data, "pagecount");
        int limit = parseInt(data, "limit");
        int total = parseInt(data, "total");
        if (limit <= 0) limit = 20;
        if (pagecount <= 0 && total > 0) pagecount = (int) Math.ceil(total / (double) limit);

        return Result.get().vod(list).page(page, pagecount, limit, total).string();
    }

    // ==================== 播放解析 ====================

    @Override
    public String playerContent(String flag, String id, List<String> vipFlags) throws Exception {
        // DYTT 的播放地址直接返回 m3u8, 但域名可能被替换 (vip.dytt-*), 这里做兼容处理
        String url = id;
        if (!TextUtils.isEmpty(url) && url.startsWith("http")) {
            // 部分旧域名替换 (站点公告提到)
            url = url.replace("vip.dytt-watch.com", "vip.dytt-broadcast.com")
                    .replace("vod.dyttjiexi.com/?url=", "");
            // 如果带解析接口前缀, 直接返回原始m3u8
        }
        return Result.get().url(url).m3u8().string();
    }

    // ==================== 分类构建 (大分类 + 小分类) ====================

    private List<Class> getClasses() throws Exception {
        if (classCache != null && !classCache.isEmpty()) return classCache;

        // 通过 ac=list 获取分类树, MacCMS 会同时返回 list + class 字段
        JsonObject data = requestApi("ac=list&pg=1");
        if (!data.has("class")) return new ArrayList<>();

        JsonArray classArr = data.getAsJsonArray("class");

        // 第一遍: 收集所有分类
        List<Class> all = new ArrayList<>();
        for (JsonElement e : classArr) {
            JsonObject c = e.getAsJsonObject();
            String typeId = getStr(c, "type_id");
            String typeName = getStr(c, "type_name");
            all.add(new Class(typeId, typeName));
        }

        // 第二遍: 按 type_pid 分组, 构建 大分类$$$小分类 的 CatVod 协议格式
        // CatVod 支持: 主分类 (有 typeFlag="1") -> 小分类跟在同一 list 后面
        // 更简单做法: 直接把所有分类平铺, 用 typeFlag 区分
        // 但 CatVod 原生支持通过 filters 做二级筛选, 这里做更友好的做法:
        //   - 返回所有分类, 顶层分类 typeFlag 置 "1" 让客户端识别
        //   - 用 filters 承载 小分类 的二级筛选
        // 考虑到 MacCMS 的 list API 同时支持 t=大分类ID 和 t=小分类ID,
        // 我们把小分类直接当作独立分类返回, 用 typeFlag="2" 标记子分类

        // 强制提升为大分类 (独立出来的小分类)
        // 短剧(36) 原挂在连续剧(2)下, 提升为顶层大分类
        String[] topLevelOverride = {"36"}; // 需要提升的 type_id
        Set<String> forcedTop = new HashSet<>(Arrays.asList(topLevelOverride));

        // 简化实现: 直接平铺所有分类, 顶层大分类在前, 小分类在后 + typeFlag 标记
        List<Class> result = new ArrayList<>();
        for (JsonElement e : classArr) {
            JsonObject c = e.getAsJsonObject();
            String typeId = getStr(c, "type_id");
            String typePid = getStr(c, "type_pid");
            boolean isTop = "0".equals(typePid) || forcedTop.contains(typeId);
            Class cls = new Class(typeId, getStr(c, "type_name"), isTop ? "1" : "2");
            result.add(cls);
        }

        classCache = result;
        return result;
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
            // 列表页可能没有 pic, 兼容处理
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
        // 简介去除 HTML 标签
        String content = getStr(item, "vod_content");
        if (!TextUtils.isEmpty(content)) {
            content = content.replaceAll("<[^>]+>", "").trim();
        } else {
            content = getStr(item, "vod_blurb").replaceAll("<[^>]+>", "").trim();
        }
        vod.setVodContent(content);

        // 多播放线路
        String playFrom = getStr(item, "vod_play_from");
        String playUrl = getStr(item, "vod_play_url");
        // MacCMS 返回的 play_from 用 $$$ 分隔, play_url 对应位置也用 $$$ 分隔线路, # 分隔剧集, $ 分隔名称和URL
        // 框架约定格式一致, 直接赋值即可
        vod.setVodPlayFrom(playFrom);
        vod.setVodPlayUrl(playUrl);

        return vod;
    }

    // ==================== HTTP 请求 ====================

    /**
     * 请求 MacCMS 采集 API
     *
     * @param params URL query string (不需要带起始 ?)
     * @return JSON 对象
     */
    private JsonObject requestApi(String params) {
        String url = API_URL + "?" + params;
        String html = OkHttp.string(url, HEADER);
        if (TextUtils.isEmpty(html)) {
            return new JsonObject();
        }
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
            if (el.isJsonPrimitive()) {
                return el.getAsString();
            }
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
            try {
                return obj.get(key).getAsInt();
            } catch (Exception ex) {
                return 0;
            }
        }
    }
}
