package com.github.catvod.spider;

import com.github.catvod.bean.Result;
import com.github.catvod.bean.Vod;
import com.github.catvod.crawler.SpiderDebug;
import com.github.catvod.net.OkHttp;
import com.github.catvod.utils.Json;
import com.github.catvod.utils.Util;

import org.json.JSONArray;
import org.json.JSONObject;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.select.Elements;

import java.net.URLEncoder;
import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * @author zhixc
 */
public class QiLeSo extends Cloud {

    private final String URL = "https://www.qileso.com/";

    private Map<String, String> getHeader() {
        Map<String, String> header = new HashMap<>();
        header.put("User-Agent", Util.CHROME);
        return header;
    }

    @Override
    public String detailContent(List<String> shareUrl) throws Exception {
        SpiderDebug.log("qileso detail args:" + Json.toJson(shareUrl));

        String id = shareUrl.get(0);
        // 已在搜索页直接拿到网盘分享地址
        if (isShareUrl(id)) return super.detailContent(shareUrl);

        String html = OkHttp.string(id, getHeader());
        Matcher matcher = SHARE_PATTERN.matcher(html);
        if (matcher.find()) {
            String url = matcher.group();
            SpiderDebug.log("qileso detail shareurl:" + url);
            return super.detailContent(List.of(url));
        }
        return "";
    }

    @Override
    public String searchContent(String key, boolean quick) throws Exception {
        // 新版搜索路径为 /s/{keyword}.html，旧的 ?s= 会被 Cloudflare 403
        String url = URL + "s/" + URLEncoder.encode(key, "UTF-8") + ".html";

        String html = OkHttp.string(url, getHeader());
        Document doc = Jsoup.parse(html);
        List<Vod> list = new ArrayList<>();

        // <div class="list"><div class="item"><a class="title">标题</a>...<a href="/d/13834.html">
        for (Element item : doc.select("div.list > div.item")) {
            Element title = item.selectFirst("a.title");
            if (title == null) continue;
            String name = title.text().trim();
            if (name.isEmpty()) continue;

            // 列表里 copyText(...) 内已带网盘分享地址，直接复用，省一次详情请求
            Matcher share = SHARE_PATTERN.matcher(item.html());
            String id = share.find() ? share.group() : "";

            if (id.isEmpty()) {
                Element detail = item.selectFirst("a[href^=/d/]");
                if (detail == null) continue;
                id = detail.attr("abs:href");
            }
            list.add(new Vod(id, name, ""));
        }

        SpiderDebug.log("qileso searchContent:" + Result.string(list));

        return Result.string(list);
    }

    private boolean isShareUrl(String url) {
        return url != null && url.startsWith("http") && SHARE_PATTERN.matcher(url).find();
    }

    private static final Pattern SHARE_PATTERN = Pattern.compile(
            "https://(?:pan\\.quark\\.cn|pan\\.baidu\\.com|www\\.aliyundrive\\.com|cloud\\.189\\.cn|www\\.123pan\\.com|www\\.123684\\.com)/[A-Za-z0-9/_?=&.-]+");
}
