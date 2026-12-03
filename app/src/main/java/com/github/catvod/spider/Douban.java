package com.github.catvod.spider;

import android.content.Context;

import com.github.catvod.bean.Class;
import com.github.catvod.bean.Result;
import com.github.catvod.bean.Vod;
import com.github.catvod.crawler.Spider;
import com.github.catvod.net.OkHttp;
import com.github.catvod.utils.Util;

import org.json.JSONArray;
import org.json.JSONObject;

import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

public class Douban extends Spider {

    private static final String API = "https://frodo.douban.com/api/v2";
    private static final String SEARCH = "https://movie.douban.com/j/new_search_subjects";
    private static final String PARAMS = "apikey=0ac44ae016490db2204ce0a042db2916&ck=&for_mobile=1";
    private static final String SEARCH_UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/122.0.0.0 Safari/537.36";
    private String extend;

    private Map<String, String> getHeader() {
        Map<String, String> header = new HashMap<>();
        header.put("Host", "frodo.douban.com");
        header.put("Connection", "Keep-Alive");
        header.put("Referer", "https://servicewechat.com/wx2f9b06c1de1ccfca/84/page-frame.html");
        header.put("User-Agent", "Mozilla/5.0 (Windows NT 6.1; WOW64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/53.0.2785.143 Safari/537.36 MicroMessenger/7.0.9.501 NetType/WIFI MiniProgramEnv/Windows WindowsWechat");
        return header;
    }

    private Map<String, String> getSearchHeader() {
        Map<String, String> header = new HashMap<>();
        header.put("Host", "movie.douban.com");
        header.put("Referer", "https://movie.douban.com/explore");
        header.put("User-Agent", SEARCH_UA);
        return header;
    }

    @Override
    public void init(Context context, String extend) throws Exception {
        this.extend = extend;
    }

    @Override
    public String homeContent(boolean filter) throws Exception {
        List<Class> classes = new ArrayList<>();
        List<String> typeIds = Arrays.asList("hot_gaia", "tv_hot", "show_hot", "movie", "tv", "rank_list_movie", "rank_list_tv");
        List<String> typeNames = Arrays.asList("热门电影", "热播剧集", "热播综艺", "电影筛选", "电视筛选", "电影榜单", "电视剧榜单");
        for (int i = 0; i < typeIds.size(); i++) classes.add(new Class(typeIds.get(i), typeNames.get(i)));
        String url = API + "/subject_collection/subject_real_time_hotest/items?" + PARAMS;
        JSONObject object = new JSONObject(OkHttp.string(url, getHeader()));
        JSONArray items = object.optJSONArray("subject_collection_items");
        return Result.string(classes, parseVodList(items), filter ? getFilters() : null);
    }

    @Override
    public String categoryContent(String tid, String pg, boolean filter, HashMap<String, String> extend) throws Exception {
        if (extend == null) extend = new HashMap<>();
        int page = Integer.parseInt(pg);
        int start = (page - 1) * 20;
        String sort = extend.get("sort") == null ? "T" : extend.get("sort");
        switch (tid) {
            case "hot_gaia":
                String area = extend.get("area");
                String hotTags = "电影" + (area == null || area.isEmpty() || area.equals("全部") ? "" : "," + area);
                return searchContent(hotTags, "U", start, page);
            case "tv_hot":
                String type = extend.get("type") == null ? "tv_hot" : extend.get("type");
                return collectionContent(type, start, page);
            case "show_hot":
                String showType = extend.get("type") == null ? "show_hot" : extend.get("type");
                return collectionContent(showType, start, page);
            case "tv":
                return searchContent(getTags("电视剧", extend), sort, start, page);
            case "rank_list_movie":
                String rankMovieType = extend.get("榜单") == null ? "movie_real_time_hotest" : extend.get("榜单");
                return collectionContent(rankMovieType, start, page);
            case "rank_list_tv":
                String rankTVType = extend.get("榜单") == null ? "tv_real_time_hotest" : extend.get("榜单");
                return collectionContent(rankTVType, start, page);
            case "movie":
            default:
                return searchContent(getTags("电影", extend), sort, start, page);
        }
    }

    private String collectionContent(String collection, int start, int page) throws Exception {
        String url = API + "/subject_collection/" + collection + "/items?" + PARAMS + "&start=" + start + "&count=20";
        JSONObject object = new JSONObject(OkHttp.string(url, getHeader()));
        List<Vod> list = parseVodList(object.optJSONArray("subject_collection_items"));
        return Result.get().vod(list).page(page, Integer.MAX_VALUE, 20, Integer.MAX_VALUE).string();
    }

    private String searchContent(String tags, String sort, int start, int page) throws Exception {
        String url = SEARCH + "?sort=" + URLEncoder.encode(sort) + "&range=0,10&tags=" + URLEncoder.encode(tags) + "&start=" + start;
        JSONObject object = new JSONObject(OkHttp.string(url, getSearchHeader()));
        List<Vod> list = parseSearchList(object.optJSONArray("data"));
        return Result.get().vod(list).page(page, Integer.MAX_VALUE, 20, Integer.MAX_VALUE).string();
    }

    private List<Vod> parseVodList(JSONArray items) {
        List<Vod> list = new ArrayList<>();
        if (items == null) return list;
        for (int i = 0; i < items.length(); i++) {
            JSONObject item = items.optJSONObject(i);
            if (item == null) continue;
            String vodId = "msearch:" + item.optString("id");
            String name = item.optString("title");
            String pic = getPic(item);
            String remark = getRating(item);
            list.add(new Vod(vodId, name, pic, remark));
        }
        return list;
    }

    private List<Vod> parseSearchList(JSONArray items) {
        List<Vod> list = new ArrayList<>();
        if (items == null) return list;
        for (int i = 0; i < items.length(); i++) {
            JSONObject item = items.optJSONObject(i);
            if (item == null) continue;
            String vodId = "msearch:" + item.optString("id");
            String name = item.optString("title");
            String pic = item.optString("cover");
            if (!pic.isEmpty()) pic = pic + "@Referer=https://movie.douban.com/@User-Agent=" + Util.CHROME;
            String rate = item.optString("rate");
            String remark = rate.isEmpty() ? "" : "评分：" + rate;
            list.add(new Vod(vodId, name, pic, remark));
        }
        return list;
    }

    private String getRating(JSONObject item) {
        try {
            JSONObject rating = item.optJSONObject("rating");
            if (rating == null) return "";
            String value = rating.optString("value");
            return "0".equals(value) ? "" : "评分：" + value;
        } catch (Exception e) {
            return "";
        }
    }

    private String getPic(JSONObject item) {
        try {
            JSONObject pic = item.optJSONObject("pic");
            String url = pic != null ? pic.optString("normal") : "";
            if (url.isEmpty()) url = item.optString("cover_url");
            if (url.isEmpty()) {
                JSONArray photos = item.optJSONArray("photos");
                if (photos != null && photos.length() > 0) url = photos.optString(0);
            }
            return url.isEmpty() ? "" : url + "@Referer=https://api.douban.com/@User-Agent=" + Util.CHROME;
        } catch (Exception e) {
            return "";
        }
    }

    private String getTags(String base, HashMap<String, String> extend) {
        StringBuilder tags = new StringBuilder(base);
        for (Map.Entry<String, String> entry : extend.entrySet()) {
            String key = entry.getKey();
            String value = entry.getValue();
            if ("sort".equals(key) || value == null || value.isEmpty() || "全部".equals(value)) continue;
            tags.append(",").append(value);
        }
        return tags.toString();
    }

    private JSONObject getFilters() {
        try {
            String str = extend == null ? "" : extend.trim();
            return str.startsWith("{") ? new JSONObject(str) : null;
        } catch (Exception e) {
            return null;
        }
    }
}
