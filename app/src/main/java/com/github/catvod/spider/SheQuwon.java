package com.github.catvod.spider;

import android.content.Context;
import android.text.TextUtils;

import com.github.catvod.bean.Class;
import com.github.catvod.bean.Result;
import com.github.catvod.bean.Vod;
import com.github.catvod.crawler.SpiderDebug;
import com.github.catvod.net.OkHttp;
import com.github.catvod.net.OkResult;
import com.github.catvod.utils.Json;
import com.github.catvod.utils.Path;
import com.google.gson.JsonObject;

import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;

import java.io.File;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 蜗牛网盘搜索（wn4k.com）。
 * <p>
 * 由 Amns 包中的 csp_SheQuwonAmns 逆向得到。原实现依赖 native 壳解密，
 * 这里改为纯 Java 实现：
 * <ul>
 *   <li>站点：https://wn4k.com</li>
 *   <li>首页分类：div.nav-links > a（/vodtype/{id}/）</li>
 *   <li>列表：div.video-grid > a（.video-title / .video-episode / img[src]）</li>
 *   <li>详情：/voddetail/{id}/，网盘链接在 .pan-group .pan-link-info 中</li>
 *   <li>搜索：/vodsearch/-------------/?wd={keyword}</li>
 * </ul>
 * 站点网盘链接需要登录，ext 支持：
 * {"shequcookie":"浏览器登录后的 Cookie","username":"账号","password":"密码"}
 * 其中 username/password 会自动调用 MacCMS 登录接口换取 Cookie。
 * 网盘解析复用仓库的 Cloud（需在网盘配置中登录夸克/UC/百度/123 等）。
 */
public class SheQuwon extends Cloud {

    private static final String SITE = "https://wn4k.com";
    private static final String UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/148.0.0.0 Safari/537.36";
    private static final Pattern TYPE_ID = Pattern.compile("vodtype/(\\d+)");
    private static final Pattern CAT_PAGE = Pattern.compile("/vodtype/[^/]*?-(\\d+)/");

    private String cookie = "";

    @Override
    public void init(Context context, String extend) throws Exception {
        super.init(context, extend);
        JsonObject ext = Json.safeObject(extend);
        cookie = ext.has("shequcookie") ? ext.get("shequcookie").getAsString() : "";
        if (TextUtils.isEmpty(cookie)) cookie = readLocalCookie(context);
        if (TextUtils.isEmpty(cookie) && ext.has("username") && ext.has("password")) {
            login(ext.get("username").getAsString(), ext.get("password").getAsString());
        }
    }

    @Override
    public String homeContent(boolean filter) {
        String html = get(SITE + "/");
        if (TextUtils.isEmpty(html)) return Result.error("请求首页失败");

        Document doc = Jsoup.parse(html, SITE);
        List<Class> classes = new ArrayList<>();
        for (Element a : doc.select("div.nav-links > a")) {
            Matcher matcher = TYPE_ID.matcher(a.attr("href"));
            if (matcher.find()) classes.add(new Class(matcher.group(1), a.text()));
        }
        return Result.string(classes, parseList(doc.select("div.video-grid > a")));
    }

    @Override
    public String categoryContent(String tid, String pg, boolean filter, HashMap<String, String> extend) {
        int page = 1;
        try {
            page = Math.max(1, Integer.parseInt(pg));
        } catch (Throwable ignored) {
        }
        String url = page == 1 ? SITE + "/vodtype/" + tid + "/" : SITE + "/vodtype/" + tid + "-" + page + "/";
        String html = get(url);
        if (TextUtils.isEmpty(html)) return Result.error("请求分类失败");

        Document doc = Jsoup.parse(html, SITE);
        List<Vod> list = parseList(doc.select("div.video-grid > a"));
        int pageCount = Math.max(page, pageCount(doc));
        return Result.string(page, pageCount, 36, pageCount * 36, list);
    }

    @Override
    public String searchContent(String key, boolean quick) {
        String html = get(SITE + "/vodsearch/-------------/?wd=" + encode(key));
        if (TextUtils.isEmpty(html)) return Result.error("搜索失败");
        Document doc = Jsoup.parse(html, SITE);
        return Result.string(parseList(doc.select("div.video-grid > a")));
    }

    @Override
    public String detailContent(List<String> ids) {
        String id = ids.get(0);
        if (id.contains("@@")) id = id.split("@@")[0];
        String url = id.startsWith("http") ? id : SITE + (id.startsWith("/") ? id : "/" + id);

        if (TextUtils.isEmpty(cookie)) return Result.error("请先登录蜗牛：ext 配置 {\"shequcookie\":\"...\"} 或 {\"username\":\"...\",\"password\":\"...\"}");

        String html = get(url);
        if (TextUtils.isEmpty(html)) return Result.error("请求详情失败");
        if (html.contains("登录后可见")) return Result.error("登录已失效，请更新 shequcookie");

        Document doc = Jsoup.parse(html, SITE);
        Vod vod = new Vod();
        vod.setVodId(id);
        vod.setVodName(text(doc.selectFirst("h1.premium-title.desktop-detail-title")));
        vod.setVodPic(abs(attr(doc.selectFirst(".detail-poster-wrapper img"), "src")));
        vod.setVodContent(text(doc.selectFirst("#detailDescText")));

        String remarks = "";
        String year = "";
        for (Element item : doc.select("div.premium-meta-grid > .meta-item")) {
            String label = text(item.selectFirst(".m-label"));
            String value = text(item.selectFirst(".m-val"));
            if (label.contains("导演")) vod.setVodDirector(value);
            else if (label.contains("主演")) vod.setVodActor(value);
            else if (label.contains("备注")) remarks = value;
            else if (label.contains("时间")) year = value.length() >= 4 ? value.substring(0, 4) : value;
        }
        vod.setVodRemarks(TextUtils.isEmpty(remarks) ? year : remarks);
        vod.setVodYear(year);

        List<PanLink> panLinks = new ArrayList<>();
        for (Element group : doc.select(".detail-panel-body .pan-group")) {
            String groupTitle = text(group.selectFirst(".pan-group-title"));
            for (Element info : group.select(".pan-link-info")) {
                String title = text(info.selectFirst(".pan-link-title"));
                String link = text(info.selectFirst(".pan-link-meta"));
                if (link.startsWith("http") && !link.contains("登录后可见")) panLinks.add(new PanLink(groupTitle, title, link));
            }
        }

        String playFrom = "";
        String playUrl = "";
        if (!panLinks.isEmpty()) {
            List<String> links = new ArrayList<>();
            for (PanLink pan : panLinks) links.add(pan.link);
            try {
                playFrom = detailContentVodPlayFrom(links);
                playUrl = detailContentVodPlayUrl(links);
            } catch (Throwable ignored) {
            }
        }

        // 115/阿里等仓库暂不支持自动解析的线路，保留原始分享链接
        List<PanLink> rawLinks = new ArrayList<>();
        if (TextUtils.isEmpty(playUrl)) rawLinks.addAll(panLinks);
        else for (PanLink pan : panLinks) if (isUnsupported(pan.link)) rawLinks.add(pan);

        if (!rawLinks.isEmpty()) {
            String rawFrom = rawFrom(rawLinks);
            String rawUrl = rawUrl(rawLinks);
            playFrom = TextUtils.isEmpty(playFrom) ? rawFrom : playFrom + "$$$" + rawFrom;
            playUrl = TextUtils.isEmpty(playUrl) ? rawUrl : playUrl + "$$$" + rawUrl;
        }

        vod.setVodPlayFrom(playFrom);
        vod.setVodPlayUrl(playUrl);
        return Result.string(vod);
    }

    @Override
    public String playerContent(String flag, String id, List<String> vipFlags) throws Exception {
        if (id != null && id.contains("@@")) id = id.substring(id.indexOf("@@") + 2);

        if (isShareLink(id)) {
            if (id.toLowerCase().contains("115.com") || id.toLowerCase().contains("115cdn"))
                return Result.error("115 网盘暂不支持自动解析，请复制链接到 115 客户端打开：" + id);

            try {
                String json = super.detailContent(Collections.singletonList(id));
                String[] first = firstEpisode(json);
                if (first != null) {
                    String play = super.playerContent(first[0], first[1], vipFlags);
                    if (!TextUtils.isEmpty(play)) return play;
                }
            } catch (Throwable ignored) {
            }
            return Result.error("解析失败，请先在网盘配置中登录对应网盘（夸克/UC/百度/123），或复制链接手动打开：" + id);
        }

        try {
            String play = super.playerContent(flag, id, vipFlags);
            return TextUtils.isEmpty(play) ? Result.error("无法播放：" + id) : play;
        } catch (Throwable e) {
            return Result.error("播放失败：" + e.getMessage());
        }
    }

    private List<Vod> parseList(org.jsoup.select.Elements cards) {
        List<Vod> list = new ArrayList<>();
        for (Element a : cards) {
            String href = a.attr("href");
            if (!href.contains("/voddetail/")) continue;
            String name = text(a.selectFirst(".video-title"));
            if (TextUtils.isEmpty(name)) name = a.attr("title");
            String pic = abs(attr(a.selectFirst("img"), "src"));
            String remark = text(a.selectFirst(".video-episode"));
            list.add(new Vod(href, name, pic, remark));
        }
        return list;
    }

    private int pageCount(Document doc) {
        int max = 1;
        for (Element a : doc.select("a[href]")) {
            Matcher matcher = CAT_PAGE.matcher(a.attr("href"));
            if (matcher.find()) {
                try {
                    max = Math.max(max, Integer.parseInt(matcher.group(1)));
                } catch (Throwable ignored) {
                }
            }
        }
        return max;
    }

    private String[] firstEpisode(String json) {
        if (TextUtils.isEmpty(json)) return null;
        try {
            JsonObject root = Json.safeObject(json);
            com.google.gson.JsonArray list = root.getAsJsonArray("list");
            if (list == null || list.size() == 0) return null;
            JsonObject vod = list.get(0).getAsJsonObject();
            String from = vod.has("vod_play_from") ? vod.get("vod_play_from").getAsString() : "";
            String url = vod.has("vod_play_url") ? vod.get("vod_play_url").getAsString() : "";
            if (TextUtils.isEmpty(from) || TextUtils.isEmpty(url)) return null;
            String fromFlag = from.split("\\$\\$\\$")[0];
            String firstItem = url.split("\\$\\$\\$")[0].split("#")[0];
            int index = firstItem.indexOf('$');
            return new String[]{fromFlag, index >= 0 ? firstItem.substring(index + 1) : firstItem};
        } catch (Throwable e) {
            return null;
        }
    }

    private void login(String username, String password) {
        Map<String, String> params = new LinkedHashMap<>();
        params.put("user_name", username);
        params.put("user_pwd", password);
        Map<String, String> header = new HashMap<>();
        header.put("User-Agent", UA);
        header.put("Referer", SITE + "/user/login/");
        try {
            OkResult result = OkHttp.post(SITE + "/index.php/user/login", params, header);
            JsonObject json = Json.safeObject(result.getBody());
            if (!json.has("code") || json.get("code").getAsInt() != 1) {
                SpiderDebug.log("SheQuwon login failed: " + result.getBody());
                return;
            }
            Map<String, String> cookies = new LinkedHashMap<>();
            for (Map.Entry<String, List<String>> entry : result.getResp().entrySet()) {
                if (!"set-cookie".equalsIgnoreCase(entry.getKey())) continue;
                for (String value : entry.getValue()) {
                    String pair = value.split(";", 2)[0].trim();
                    int index = pair.indexOf('=');
                    if (index > 0) cookies.put(pair.substring(0, index).trim(), pair.substring(index + 1).trim());
                }
            }
            StringBuilder builder = new StringBuilder();
            for (Map.Entry<String, String> entry : cookies.entrySet()) {
                if (builder.length() > 0) builder.append("; ");
                builder.append(entry.getKey()).append('=').append(entry.getValue());
            }
            cookie = builder.toString();
        } catch (Throwable e) {
            SpiderDebug.log("SheQuwon login error: " + e.getMessage());
        }
    }

    private String readLocalCookie(Context context) {
        try {
            File file = new File(context.getFilesDir(), "shequwon");
            if (!file.exists()) return "";
            JsonObject json = Json.safeObject(Path.read(file));
            return json.has("cookie") ? json.get("cookie").getAsString() : "";
        } catch (Throwable e) {
            return "";
        }
    }

    private String get(String url) {
        try {
            return OkHttp.string(url, headers());
        } catch (Throwable e) {
            return "";
        }
    }

    private Map<String, String> headers() {
        Map<String, String> header = new LinkedHashMap<>();
        header.put("User-Agent", UA);
        header.put("Referer", SITE + "/");
        header.put("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8");
        header.put("Accept-Language", "zh-CN,zh;q=0.9");
        if (!TextUtils.isEmpty(cookie)) header.put("Cookie", cookie);
        return header;
    }

    private String encode(String key) {
        try {
            return URLEncoder.encode(key, "UTF-8");
        } catch (Throwable e) {
            return key;
        }
    }

    private String abs(String url) {
        if (TextUtils.isEmpty(url)) return url;
        if (url.startsWith("//")) return "https:" + url;
        if (url.startsWith("/")) return SITE + url;
        return url;
    }

    private boolean isShareLink(String url) {
        if (url == null || !url.startsWith("http")) return false;
        String value = url.toLowerCase();
        return value.contains("pan.quark.cn/s/") || value.contains("drive.uc.cn/s/") || value.contains("pan.baidu.com/s/")
                || value.contains("123pan.com") || value.contains("123684.com") || value.contains("123865.com")
                || value.contains("cloud.189.cn") || value.contains("caiyun.139.com")
                || value.contains("115.com") || value.contains("115cdn")
                || value.contains("aliyundrive.com") || value.contains("alipan.com");
    }

    private boolean isUnsupported(String url) {
        String key = panKey(url);
        return "115".equals(key) || "ali".equals(key) || "网盘".equals(key);
    }

    private String panKey(String url) {
        String value = url.toLowerCase();
        if (value.contains("quark.cn")) return "quark";
        if (value.contains("drive.uc.cn")) return "uc";
        if (value.contains("pan.baidu.com")) return "BD";
        if (value.contains("123pan.com") || value.contains("123684.com") || value.contains("123865.com")) return "pan123";
        if (value.contains("cloud.189.cn")) return "天意";
        if (value.contains("caiyun.139.com")) return "移动";
        if (value.contains("115.com") || value.contains("115cdn")) return "115";
        if (value.contains("aliyundrive.com") || value.contains("alipan.com")) return "ali";
        return "网盘";
    }

    private String rawFrom(List<PanLink> links) {
        LinkedHashSet<String> keys = new LinkedHashSet<>();
        for (PanLink pan : links) keys.add(panKey(pan.link));
        return join("$$$", new ArrayList<>(keys));
    }

    private String rawUrl(List<PanLink> links) {
        LinkedHashMap<String, List<String>> groups = new LinkedHashMap<>();
        for (PanLink pan : links) {
            List<String> items = groups.get(panKey(pan.link));
            if (items == null) groups.put(panKey(pan.link), items = new ArrayList<>());
            String name = TextUtils.isEmpty(pan.title) ? pan.group : pan.title;
            items.add(name + "$" + pan.link);
        }
        List<String> list = new ArrayList<>();
        for (List<String> items : groups.values()) list.add(join("#", items));
        return join("$$$", list);
    }

    private String join(String separator, List<String> list) {
        StringBuilder builder = new StringBuilder();
        for (String item : list) {
            if (builder.length() > 0) builder.append(separator);
            builder.append(item);
        }
        return builder.toString();
    }

    private String text(Element element) {
        return element == null ? "" : element.text().trim();
    }

    private String attr(Element element, String name) {
        return element == null ? "" : element.attr(name).trim();
    }

    private static class PanLink {
        final String group;
        final String title;
        final String link;

        PanLink(String group, String title, String link) {
            this.group = group;
            this.title = title;
            this.link = link;
        }
    }
}
