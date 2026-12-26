package com.github.catvod.spider;

import com.github.catvod.crawler.Spider;
import com.github.catvod.crawler.SpiderDebug;
import org.json.JSONArray;
import org.json.JSONObject;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.select.Elements;

import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Yhdm - TVBox爬虫 (站点: yhdm.at 樱花动漫)
 * 架构: PHP 模板站 + 播放接口 /_get_plays/{id}/{ep} 直接返回 m3u8 直链
 * 说明: 首页/列表/搜索为服务端渲染 HTML，播放地址走 JSON 接口，无需解析器
 * 生成时间: 2026-12-27
 *
 * 使用方法:
 * TVBox配置中 api 填 csp_Yhdm
 */
public class Yhdm extends Spider {

    private static final String SITE = "https://yhdm.at";
    private static final String UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36";
    private static final int TIMEOUT = 15000;

    private static final String[][] CLASSES = {
            {"jp", "日本动漫"},
            {"cn", "大陆动漫"},
            {"us", "欧美动漫"},
            {"latest", "最近更新"}
    };

    // ==================== 首页内容 ====================
    @Override
    public String homeContent(boolean filter) {
        try {
            JSONObject result = new JSONObject();
            JSONArray classes = new JSONArray();
            for (String[] c : CLASSES) {
                classes.put(new JSONObject().put("type_id", c[0]).put("type_name", c[1]));
            }
            result.put("class", classes);

            Document doc = Jsoup.parse(fetch(SITE), SITE);
            Map<String, JSONObject> videos = new LinkedHashMap<>();
            // 首页卡片(最新更新): <li><a href="/vod-play/{id}/ep{n}.html"><img ...
            collectCardItems(doc, videos);
            // 首页推荐列表: <li><a href="/vod/{id}.html"><h6>标题</h6>
            collectListItems(doc, videos);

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
            String url;
            if ("latest".equals(tid)) {
                url = SITE + "/latest/?page=" + page;
            } else if ("all".equals(tid) || tid.isEmpty()) {
                url = SITE + "/list?page=" + page;
            } else {
                url = SITE + "/list/?country=" + tid + "&page=" + page;
            }

            Document doc = Jsoup.parse(fetch(url), SITE);
            Map<String, JSONObject> videos = new LinkedHashMap<>();

            if ("latest".equals(tid)) {
                collectCardItems(doc, videos);
            } else {
                // 列表页条目: <li><a href="/vod/{id}.html"><img .../>...<h6>标题</h6>
                collectListItems(doc, videos);
                if (videos.isEmpty()) collectCardItems(doc, videos);
            }

            // 分页: 共3535条数据 页次：2/148页
            int pageCount = page + 1;
            Matcher pm = Pattern.compile("页次：\\d+/(\\d+)页").matcher(doc.select(".pages").text());
            if (pm.find()) pageCount = Integer.parseInt(pm.group(1));

            JSONArray list = new JSONArray();
            for (JSONObject v : videos.values()) list.put(v);

            JSONObject result = new JSONObject();
            result.put("page", page);
            result.put("pagecount", pageCount);
            result.put("limit", 30);
            result.put("total", pageCount * 30);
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
        try {
            String url = SITE + "/search?q=" + URLEncoder.encode(key, "UTF-8");
            Document doc = Jsoup.parse(fetch(url), SITE);

            JSONArray list = new JSONArray();
            for (Element li : doc.select("#search_list li")) {
                Element a = li.selectFirst("a[href^=/vod/]");
                if (a == null) continue;
                Matcher m = Pattern.compile("/vod/(\\d+)\\.html").matcher(a.attr("href"));
                if (!m.find()) continue;

                Element img = li.selectFirst("img");
                Element h6 = li.selectFirst("h6");
                JSONObject vod = new JSONObject();
                vod.put("vod_id", m.group(1));
                vod.put("vod_name", h6 != null ? h6.text() : (img != null ? img.attr("alt") : ""));
                vod.put("vod_pic", img != null ? abs(img.attr("src")) : "");

                String remarks = "";
                for (Element div : li.select("div.small")) {
                    if (div.text().contains("年份")) {
                        remarks = div.text().replace("年份：", "").trim();
                        break;
                    }
                }
                vod.put("vod_remarks", remarks);
                list.put(vod);
            }

            JSONObject result = new JSONObject();
            result.put("list", list);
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
            Document doc = Jsoup.parse(fetch(SITE + "/vod/" + id + ".html"), SITE);

            Element h1 = doc.selectFirst("h1.names");
            Element img = doc.selectFirst(".detail-poster img");

            JSONObject vod = new JSONObject();
            vod.put("vod_id", id);
            vod.put("vod_name", h1 != null ? h1.text() : "");
            vod.put("vod_pic", img != null ? abs(img.attr("src")) : "");

            String info = doc.select(".detail-left").text();
            Matcher area = Pattern.compile("地区：\\s*([^\\s]{1,10})").matcher(info);
            if (area.find()) vod.put("vod_area", area.group(1));
            Matcher year = Pattern.compile("年代：\\s*(\\d{4})").matcher(info);
            if (year.find()) vod.put("vod_year", year.group(1));
            Matcher alias = Pattern.compile("别名：\\s*(.+?)(?:\\s*地区|$)").matcher(info);
            if (alias.find()) vod.put("vod_content", alias.group(1).trim());

            // 剧集列表: 倒序输出，按集数升序排列
            List<Element> eps = new ArrayList<>(doc.select(".ep-panel a[href^=/vod-play/]"));
            eps.sort(Comparator.comparingInt(e -> epNumber(e.attr("href"))));

            StringBuilder playUrl = new StringBuilder();
            int count = 0;
            for (Element ep : eps) {
                String name = ep.attr("title");
                if (name.isEmpty()) name = ep.text().trim();
                if (name.isEmpty()) name = "第" + (++count) + "集";
                if (playUrl.length() > 0) playUrl.append("#");
                playUrl.append(name).append("$").append(ep.attr("href"));
            }
            vod.put("vod_play_from", "樱花动漫");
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
            // id 形如 /vod-play/202696729/ep12.html
            Matcher m = Pattern.compile("/vod-play/(\\d+)/(ep\\d+)").matcher(id);
            if (m.find()) {
                String api = SITE + "/_get_plays/" + m.group(1) + "/" + m.group(2);
                JSONObject resp = new JSONObject(fetch(api));
                JSONArray plays = resp.optJSONArray("video_plays");
                if (plays != null) {
                    for (int i = 0; i < plays.length(); i++) {
                        String url = plays.getJSONObject(i).optString("play_data", "");
                        if (url.contains("m3u8") || url.contains(".mp4")) {
                            return playResult(url);
                        }
                    }
                    if (plays.length() > 0) {
                        String url = plays.getJSONObject(0).optString("play_data", "");
                        if (!url.isEmpty()) return playResult(url);
                    }
                }
            }

            // 兜底: 交给解析器处理播放页
            JSONObject result = new JSONObject();
            result.put("parse", 1);
            result.put("playUrl", "");
            result.put("url", id.startsWith("http") ? id : SITE + id);
            return result.toString();
        } catch (Exception e) {
            SpiderDebug.log(e);
            return "";
        }
    }

    private String playResult(String url) throws Exception {
        JSONObject result = new JSONObject();
        result.put("parse", 0);
        result.put("playUrl", "");
        result.put("url", url);
        JSONObject headers = new JSONObject();
        headers.put("User-Agent", UA);
        result.put("header", headers.toString());
        return result.toString();
    }

    private int epNumber(String href) {
        Matcher m = Pattern.compile("/ep(\\d+)").matcher(href);
        return m.find() ? Integer.parseInt(m.group(1)) : 0;
    }

    /**
     * 解析最新更新/首页卡片: <li><a href="/vod-play/{id}/ep{n}.html"><img/><span class="ep_name">
     */
    private void collectCardItems(Document doc, Map<String, JSONObject> out) throws Exception {
        for (Element li : doc.select("li")) {
            Element a = li.selectFirst("a[href^=/vod-play/]");
            if (a == null) continue;
            Matcher m = Pattern.compile("/vod-play/(\\d+)/").matcher(a.attr("href"));
            if (!m.find()) continue;
            String id = m.group(1);
            if (out.containsKey(id)) continue;

            Element img = li.selectFirst("img");
            Element nameSpan = li.selectFirst(".name");
            String name = nameSpan != null ? nameSpan.text() : (img != null ? img.attr("alt") : "");

            JSONObject vod = new JSONObject();
            vod.put("vod_id", id);
            vod.put("vod_name", name);
            vod.put("vod_pic", img != null ? abs(img.attr("src")) : SITE + "/pic_s/" + id + ".jpg");
            Element tip = li.selectFirst(".ep-tip");
            if (tip == null) tip = li.selectFirst(".ep_name");
            vod.put("vod_remarks", tip != null ? tip.text() : "");
            out.put(id, vod);
        }
    }

    /**
     * 解析列表条目: <li><a href="/vod/{id}.html"><img/><h6>标题</h6><div class="small">类型</div>
     */
    private void collectListItems(Document doc, Map<String, JSONObject> out) throws Exception {
        for (Element li : doc.select("ul.list-unstyled > li")) {
            Element a = li.selectFirst("a[href^=/vod/]");
            if (a == null) continue;
            Matcher m = Pattern.compile("/vod/(\\d+)\\.html").matcher(a.attr("href"));
            if (!m.find()) continue;
            String id = m.group(1);
            if (out.containsKey(id)) continue;

            Element img = li.selectFirst("img");
            Element h6 = li.selectFirst("h6");
            JSONObject vod = new JSONObject();
            vod.put("vod_id", id);
            vod.put("vod_name", h6 != null ? h6.text() : (img != null ? img.attr("alt") : ""));
            vod.put("vod_pic", img != null ? abs(img.attr("src")) : SITE + "/pic_s/" + id + ".jpg");
            Elements smalls = li.select("div.small");
            vod.put("vod_remarks", smalls.size() > 0 ? smalls.get(0).text() : "");
            out.put(id, vod);
        }
    }

    private String abs(String url) {
        if (url == null || url.isEmpty()) return "";
        if (url.startsWith("http")) return url;
        if (url.startsWith("//")) return "https:" + url;
        if (url.startsWith("/")) return SITE + url;
        return SITE + "/" + url;
    }

    private String fetch(String url) {
        try {
            return Jsoup.connect(url)
                    .userAgent(UA)
                    .timeout(TIMEOUT)
                    .header("Referer", SITE + "/")
                    .header("Accept", "text/html,application/xhtml+xml,application/json,*/*;q=0.8")
                    .header("Accept-Language", "zh-CN,zh;q=0.9")
                    .ignoreContentType(true)
                    .execute()
                    .body();
        } catch (Exception e) {
            SpiderDebug.log(e);
            return "";
        }
    }
}
