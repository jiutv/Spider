package com.github.catvod.spider;

import com.github.catvod.crawler.Spider;
import com.github.catvod.crawler.SpiderDebug;
import org.json.JSONArray;
import org.json.JSONObject;
import org.jsoup.Jsoup;

import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Nangua - TVBox爬虫 (站点: nangua1.tv 南瓜影视)
 * 架构: Vite SPA + 官方 JSON API，接口直接返回 m3u8 直链，无需解析器
 * 接口:
 *   /api/home                         首页(rows)
 *   /api/channel/{tid}?page=&size=      分类列表
 *   /api/search?q=&page=&size=          搜索
 *   /api/video/{id}                    详情(含多线路剧集 m3u8)
 *   /api/catalog/types                 分类筛选项
 * 生成时间: 2026-12-27
 *
 * 使用方法:
 * TVBox配置中 api 填 csp_Nangua
 */
public class Nangua extends Spider {

    private static final String SITE = "https://nangua1.tv";
    private static final String API = SITE + "/api";
    private static final String UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36";
    private static final int TIMEOUT = 15000;
    private static final int PAGE_SIZE = 30;

    private static final String[][] CLASSES = {
            {"movie", "电影"},
            {"drama", "电视剧"},
            {"variety", "综艺"},
            {"anime", "动漫"},
            {"short", "短剧"},
            {"doc", "纪录片"}
    };

    // ==================== 首页内容 ====================
    @Override
    public String homeContent(boolean filter) {
        try {
            JSONObject home = new JSONObject(fetch(API + "/home")).optJSONObject("data");
            if (home == null) return "";

            JSONObject result = new JSONObject();
            JSONArray classes = new JSONArray();
            for (String[] c : CLASSES) {
                classes.put(new JSONObject().put("type_id", c[0]).put("type_name", c[1]));
            }
            result.put("class", classes);

            if (filter) {
                JSONObject filters = buildFilters();
                if (filters.length() > 0) result.put("filters", filters);
            }

            // 首页数据: hero + rows 去重合并
            Map<String, JSONObject> videos = new LinkedHashMap<>();
            JSONArray hero = home.optJSONArray("hero");
            if (hero != null) {
                for (int i = 0; i < hero.length(); i++) {
                    JSONObject v = vodFromItem(hero.getJSONObject(i));
                    videos.put(v.optString("vod_id"), v);
                }
            }
            JSONArray rows = home.optJSONArray("rows");
            if (rows != null) {
                for (int i = 0; i < rows.length(); i++) {
                    JSONArray list = rows.getJSONObject(i).optJSONArray("videos");
                    if (list == null) continue;
                    for (int j = 0; j < list.length(); j++) {
                        JSONObject v = vodFromItem(list.getJSONObject(j));
                        videos.put(v.optString("vod_id"), v);
                    }
                }
            }

            JSONArray list = new JSONArray();
            for (JSONObject v : videos.values()) list.put(v);
            result.put("list", list);
            return result.toString();
        } catch (Exception e) {
            SpiderDebug.log(e);
            return "";
        }
    }

    // ==================== 分类内容 ====================
    @Override
    public String categoryContent(String tid, String pg, boolean filter, HashMap<String, String> extend) {
        try {
            int page = pg.isEmpty() ? 1 : Integer.parseInt(pg);
            StringBuilder url = new StringBuilder(API + "/channel/" + tid);
            url.append("?page=").append(page).append("&size=").append(PAGE_SIZE);

            if (extend != null) {
                if (notEmpty(extend.get("genre")))
                    url.append("&genre=").append(URLEncoder.encode(extend.get("genre"), "UTF-8"));
                if (notEmpty(extend.get("region")))
                    url.append("&region=").append(URLEncoder.encode(extend.get("region"), "UTF-8"));
                if (notEmpty(extend.get("year")))
                    url.append("&year=").append(URLEncoder.encode(extend.get("year"), "UTF-8"));
                if (notEmpty(extend.get("sort")))
                    url.append("&sort=").append(extend.get("sort"));
            }

            JSONObject data = new JSONObject(fetch(url.toString())).optJSONObject("data");
            if (data == null) return "";

            JSONArray list = parseList(data.optJSONArray("list"));
            int total = data.optInt("total", list.length());
            int pageCount = total > 0 ? (total + PAGE_SIZE - 1) / PAGE_SIZE : page + 1;

            JSONObject result = new JSONObject();
            result.put("page", page);
            result.put("pagecount", pageCount);
            result.put("limit", PAGE_SIZE);
            result.put("total", total);
            result.put("list", list);
            return result.toString();
        } catch (Exception e) {
            SpiderDebug.log(e);
            return "";
        }
    }

    // ==================== 搜索内容 ====================
    @Override
    public String searchContent(String key, boolean quick) {
        return searchContent(key, quick, "1");
    }

    @Override
    public String searchContent(String key, boolean quick, String pg) {
        try {
            int page = pg.isEmpty() ? 1 : Integer.parseInt(pg);
            String url = API + "/search?q=" + URLEncoder.encode(key, "UTF-8")
                    + "&page=" + page + "&size=" + PAGE_SIZE;
            JSONObject data = new JSONObject(fetch(url)).optJSONObject("data");
            if (data == null) return "";

            JSONObject result = new JSONObject();
            result.put("list", parseList(data.optJSONArray("list")));
            return result.toString();
        } catch (Exception e) {
            SpiderDebug.log(e);
            return "";
        }
    }

    // ==================== 详情内容 ====================
    @Override
    public String detailContent(List<String> ids) {
        try {
            String id = ids.get(0).replaceAll("\\D+", "");
            JSONObject data = new JSONObject(fetch(API + "/video/" + id)).optJSONObject("data");
            if (data == null) return "";

            JSONObject vod = new JSONObject();
            vod.put("vod_id", id);
            vod.put("vod_name", data.optString("title"));
            vod.put("vod_pic", data.optString("cover"));
            vod.put("type_name", data.optString("category"));
            vod.put("vod_year", data.optString("year"));
            vod.put("vod_area", data.optString("region"));
            vod.put("vod_remarks", data.optString("latest"));
            vod.put("vod_director", data.optString("director"));
            vod.put("vod_actor", joinArray(data.optJSONArray("actors")));
            vod.put("vod_content", Jsoup.parse(data.optString("description", "")).text());

            // 多线路剧集: sources[].episodes[]
            JSONArray sources = data.optJSONArray("sources");
            StringBuilder from = new StringBuilder();
            StringBuilder playUrl = new StringBuilder();
            if (sources != null) {
                for (int i = 0; i < sources.length(); i++) {
                    JSONObject source = sources.getJSONObject(i);
                    JSONArray eps = source.optJSONArray("episodes");
                    if (eps == null || eps.length() == 0) continue;

                    List<JSONObject> items = new ArrayList<>();
                    for (int j = 0; j < eps.length(); j++) items.add(eps.getJSONObject(j));
                    items.sort(Comparator.comparingInt(o -> o.optInt("num")));

                    StringBuilder group = new StringBuilder();
                    for (JSONObject ep : items) {
                        String url = ep.optString("url");
                        if (url.isEmpty()) continue;
                        if (group.length() > 0) group.append("#");
                        group.append(ep.optString("name", "播放")).append("$").append(url);
                    }
                    if (group.length() == 0) continue;

                    if (from.length() > 0) {
                        from.append("$$$");
                        playUrl.append("$$$");
                    }
                    from.append(source.optString("name", "线路" + (i + 1)));
                    playUrl.append(group);
                }
            }
            vod.put("vod_play_from", from.toString());
            vod.put("vod_play_url", playUrl.toString());

            JSONArray list = new JSONArray();
            list.put(vod);
            JSONObject result = new JSONObject();
            result.put("list", list);
            return result.toString();
        } catch (Exception e) {
            SpiderDebug.log(e);
            return "";
        }
    }

    // ==================== 播放内容 ====================
    @Override
    public String playerContent(String flag, String id, List<String> vipFlags) {
        try {
            JSONObject result = new JSONObject();
            result.put("parse", 0);
            result.put("playUrl", "");
            result.put("url", id);
            JSONObject headers = new JSONObject();
            headers.put("User-Agent", UA);
            result.put("header", headers.toString());
            return result.toString();
        } catch (Exception e) {
            SpiderDebug.log(e);
            return "";
        }
    }

    // ==================== 工具方法 ====================
    private JSONArray parseList(JSONArray items) throws Exception {
        JSONArray list = new JSONArray();
        if (items == null) return list;
        for (int i = 0; i < items.length(); i++) {
            list.put(vodFromItem(items.optJSONObject(i)));
        }
        return list;
    }

    private JSONObject vodFromItem(JSONObject item) throws Exception {
        JSONObject vod = new JSONObject();
        vod.put("vod_id", item.optString("id"));
        vod.put("vod_name", item.optString("title"));
        vod.put("vod_pic", item.optString("cover"));
        String remarks = item.optString("latest");
        if (remarks.isEmpty()) remarks = item.optString("category");
        vod.put("vod_remarks", remarks);
        return vod;
    }

    private JSONObject buildFilters() throws Exception {
        JSONObject filters = new JSONObject();
        JSONObject types;
        try {
            types = new JSONObject(fetch(API + "/catalog/types")).optJSONObject("data");
        } catch (Exception e) {
            SpiderDebug.log(e);
            return filters;
        }
        if (types == null) return filters;

        JSONArray years = new JSONArray();
        years.put(new JSONObject().put("n", "全部").put("v", ""));
        for (int y = 2026; y >= 2015; y--) years.put(new JSONObject().put("n", String.valueOf(y)).put("v", String.valueOf(y)));

        for (String[] c : CLASSES) {
            JSONArray genres = types.optJSONArray(c[0]);
            JSONArray values = new JSONArray();
            values.put(new JSONObject().put("n", "全部").put("v", ""));
            if (genres != null) {
                for (int i = 0; i < genres.length(); i++) {
                    String g = genres.optString(i);
                    values.put(new JSONObject().put("n", g).put("v", g));
                }
            }

            JSONArray ext = new JSONArray();
            ext.put(new JSONObject().put("key", "genre").put("name", "类型").put("value", values));
            ext.put(new JSONObject().put("key", "year").put("name", "年份").put("value", years));
            filters.put(c[0], ext);
        }
        return filters;
    }

    private String joinArray(JSONArray arr) {
        if (arr == null) return "";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < arr.length(); i++) {
            if (sb.length() > 0) sb.append(" / ");
            sb.append(arr.optString(i));
        }
        return sb.toString();
    }

    private boolean notEmpty(String s) {
        return s != null && !s.isEmpty();
    }

    private String fetch(String url) {
        try {
            return Jsoup.connect(url)
                    .userAgent(UA)
                    .timeout(TIMEOUT)
                    .header("Referer", SITE + "/")
                    .header("Accept", "application/json, text/plain, */*")
                    .ignoreContentType(true)
                    .execute()
                    .body();
        } catch (Exception e) {
            SpiderDebug.log(e);
            return "";
        }
    }
}
