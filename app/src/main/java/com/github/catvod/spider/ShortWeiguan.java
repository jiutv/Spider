package com.github.catvod.spider;

import android.content.Context;
import android.os.Build;
import android.text.TextUtils;
import android.util.Base64;
import com.github.catvod.crawler.Spider;
import com.github.catvod.net.OkHttp;
import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

public class ShortWeiguan extends Spider {
    private static final String BASE_URL = "https://api.drama.9ddm.com";
    private String deviceName = "";
    private String deviceFirm = "";
    private String clientInfo = "";

    private static String httpGet(String url, Map<String, String> headers) throws Exception {
        HttpURLConnection connection = (HttpURLConnection) new URL(url).openConnection();
        connection.setConnectTimeout(15000);
        connection.setReadTimeout(15000);
        connection.setRequestMethod("GET");
        if (headers != null) {
            for (Map.Entry<String, String> entry : headers.entrySet()) {
                if (entry.getKey() != null && entry.getValue() != null) {
                    connection.setRequestProperty(entry.getKey(), entry.getValue());
                }
            }
        }
        InputStream stream = connection.getResponseCode() >= 200 && connection.getResponseCode() < 300
                ? connection.getInputStream()
                : connection.getErrorStream();
        if (stream == null) {
            return "";
        }
        StringBuilder response = new StringBuilder();
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(stream, StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                response.append(line);
            }
        }
        return response.toString();
    }

    private static String httpPostJson(String url, JSONObject body, Map<String, String> headers) throws Exception {
        HttpURLConnection connection = (HttpURLConnection) new URL(url).openConnection();
        connection.setConnectTimeout(15000);
        connection.setReadTimeout(15000);
        connection.setRequestMethod("POST");
        connection.setDoOutput(true);
        connection.setDoInput(true);
        // 服务端 Spring @RequestBody，缺少该头会直接 415，导致分类/搜索全空
        connection.setRequestProperty("Content-Type", "application/json; charset=utf-8");
        if (headers != null) {
            for (Map.Entry<String, String> entry : headers.entrySet()) {
                if (entry.getKey() != null && entry.getValue() != null) {
                    connection.setRequestProperty(entry.getKey(), entry.getValue());
                }
            }
        }
        if (body != null) {
            byte[] bytes = body.toString().getBytes(StandardCharsets.UTF_8);
            connection.setRequestProperty("Content-Length", String.valueOf(bytes.length));
            try (OutputStream outputStream = connection.getOutputStream()) {
                outputStream.write(bytes);
            }
        }
        int code = connection.getResponseCode();
        InputStream stream = code >= 200 && code < 300 ? connection.getInputStream() : connection.getErrorStream();
        StringBuilder response = new StringBuilder();
        if (stream != null) {
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(stream, StandardCharsets.UTF_8))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    response.append(line);
                }
            }
        }
        lastHttpCode = code;
        lastRaw = response.toString();
        return lastRaw;
    }

    /** 最近一次 POST 的 HTTP 状态码与原始响应，用于分类为空时定位问题 */
    private static volatile int lastHttpCode = 0;
    private static volatile String lastRaw = "";

    private Map<String, String> defaultHeaders() {
        Map<String, String> headers = new HashMap<>();
        headers.put("User-Agent", "okhttp/5.1.0");
        return headers;
    }

    private String buildQuerySuffix() {
        return "?version_code=1600&version_name=1.6.0"
                + "&device_name=" + urlEncode(deviceName)
                + "&device_type=phone"
                + "&is_first_day=true"
                + "&is_first_24h=true"
                + "&app_launch_way=icon"
                + "&default_homepage=homepage_interaction"
                + "&device_owning_firm=" + urlEncode(deviceFirm)
                + "&font_scale=default"
                + "&os_type=1"
                + "&clientInfo=" + urlEncode(clientInfo);
    }

    private static String urlEncode(String value) {
        try {
            return URLEncoder.encode(value == null ? "" : value, StandardCharsets.UTF_8.name());
        } catch (Exception e) {
            return value == null ? "" : value;
        }
    }

    private static String md5(String input) {
        try {
            byte[] digest = MessageDigest.getInstance("MD5").digest(input.getBytes(StandardCharsets.UTF_8));
            StringBuilder builder = new StringBuilder();
            for (byte b : digest) {
                String hex = Integer.toHexString(b & 0xFF);
                if (hex.length() == 1) {
                    builder.append('0');
                }
                builder.append(hex);
            }
            return builder.toString();
        } catch (Exception e) {
            return input;
        }
    }

    private static JSONArray toJSONArray(List<JSONObject> list) throws JSONException {   // ← 改了
        JSONArray array = new JSONArray();
        for (JSONObject item : list) {
            if (item != null) {
                array.put(item);
            }
        }
        return array;
    }

    private ArrayList<JSONObject> parseList(JSONArray items) throws JSONException {
        ArrayList<JSONObject> result = new ArrayList<>();
        if (items == null) {
            return result;
        }
        for (int i = 0; i < items.length(); i++) {
            JSONObject item = items.getJSONObject(i);
            JSONObject entry = new JSONObject();
            entry.put("vod_id", item.optString("oneId"));
            entry.put("vod_name", item.optString("title"));
            entry.put("vod_pic", item.optString("horzPoster"));
            entry.put("vod_remarks", item.optString("episodeCount"));
            result.add(entry);
        }
        return result;
    }

    private String searchUrl(String path) {
        return BASE_URL + path + buildQuerySuffix();
    }

    private static final String[] FALLBACK_TAGS = {
            "情感", "异能", "复仇", "乡村", "修仙", "古装", "正能量", "都市", "爱情", "家庭",
            "玄幻", "喜剧", "年代", "末世", "悬疑", "言情", "高武", "职场", "神豪", "科幻",
            "灵异", "仙侠", "诡异", "奇幻", "民国", "虐恋", "青春", "娱乐圈", "传统文化", "游戏"
    };

    /** 站点直链偶尔给 http，TVBox 会拦，统一升级 */
    private static String fixUrl(String url) {
        String s = url == null ? "" : url.trim();
        if (s.isEmpty() || "null".equals(s)) return "";
        if (s.startsWith("//")) return "https:" + s;
        if (s.startsWith("http://")) return "https://" + s.substring(7);
        return s;
    }

    /** 接口偶发 500/超时，统一重试 3 次 */
    private String getRetry(String url) {
        for (int i = 0; i < 3; i++) {
            try {
                String resp = httpGet(url, defaultHeaders());
                if (resp != null && resp.contains("\"code\":200")) return resp;
                if (resp != null && resp.contains("\"code\": 200")) return resp;
            } catch (Exception ignored) {
            }
        }
        return "";
    }

    private String postRetry(JSONObject body) {
        String url = searchUrl("/drama/home/search");
        for (int i = 0; i < 3; i++) {
            try {
                String resp = httpPostJson(url, body, defaultHeaders());
                if (isOk(resp)) return resp;
            } catch (Exception ignored) {
            }
        }
        // 兜底：走 TVBox 内置 OkHttp，设备上 HttpURLConnection 偶发被拦时仍能取到数据
        try {
            Map<String, String> headers = defaultHeaders();
            headers.put("Content-Type", "application/json; charset=utf-8");
            String resp = OkHttp.post(url, body.toString(), headers).getBody();
            lastHttpCode = -1;
            lastRaw = resp == null ? "" : resp;
            if (isOk(resp)) return resp;
        } catch (Exception ignored) {
        }
        return "";
    }

    private static boolean isOk(String resp) {
        return resp != null && (resp.contains("\"code\":200") || resp.contains("\"code\": 200"));
    }

    private static String pickUrl(JSONArray clarity) {
        if (clarity == null || clarity.length() == 0) return "";
        String best = "";
        for (int i = 0; i < clarity.length(); i++) {
            JSONObject item = clarity.optJSONObject(i);
            if (item == null) continue;
            String url = fixUrl(item.optString("url"));
            if (url.isEmpty()) continue;
            String name = item.optString("name", "");
            if (best.isEmpty()) best = url;
            if (name.contains("1080")) return url;
        }
        return best;
    }

    public String categoryContent(String str, String str2, boolean z, HashMap<String, String> map) throws JSONException {
        if (map != null && map.containsKey("cateId")) {
            str = map.get("cateId");
        }
        int page;
        try {
            page = Integer.parseInt(str2);
        } catch (Exception e) {
            page = 1;
        }
        if (page <= 0) page = 1;
        // “推荐”走空 subject，服务端会返回混合推荐流
        String subject = "推荐".equals(str) ? "" : (str == null ? "" : str);

        JSONObject body = new JSONObject();
        body.put("audience", "全部");
        body.put("order", "最新");
        body.put("page", page);
        body.put("pageSize", 30);
        body.put("searchWord", "");
        body.put("subject", subject);

        JSONArray data = null;
        String response = postRetry(body);
        if (!TextUtils.isEmpty(response)) {
            data = new JSONObject(response).optJSONArray("data");
        }
        ArrayList<JSONObject> list = parseList(data);
        if (list.isEmpty()) {
            // 定位用：把接口真实返回暴露成一张卡，便于确认是 415/超时/风控
            JSONObject debug = new JSONObject();
            debug.put("vod_id", "debug");
            debug.put("vod_name", "接口无数据 HTTP=" + lastHttpCode);
            debug.put("vod_pic", "");
            String raw = lastRaw == null ? "" : lastRaw.replaceAll("\\s+", " ");
            debug.put("vod_remarks", raw.length() > 60 ? raw.substring(0, 60) : raw);
            list.add(debug);
        }

        JSONObject result = new JSONObject();
        result.put("page", page);
        result.put("pagecount", list.size() >= 30 ? page + 1 : page);
        result.put("limit", 30);
        result.put("total", 0);
        result.put("list", toJSONArray(list));
        return result.toString();
    }

    public String detailContent(List<String> list) throws JSONException {
        String oneId = list.get(0);
        String url = searchUrl("/drama/home/shortVideoDetail") + "&oneId=" + oneId + "&page=1&pageSize=1000&userId=0&queryAll=true";
        JSONArray entries = null;
        String response = getRetry(url);
        if (!TextUtils.isEmpty(response)) {
            // 接口返回的是 {code,msg,data:[...]}，data 是剧集数组，不是对象
            entries = new JSONObject(response).optJSONArray("data");
        }

        JSONObject item = new JSONObject();
        item.put("vod_id", oneId);
        String name = "";
        String pic = "";
        ArrayList<String> playList = new ArrayList<>();
        if (entries != null && entries.length() > 0) {
            JSONObject first = entries.optJSONObject(0);
            if (first != null) {
                name = first.optString("title");
                pic = fixUrl(first.optString("vertPoster"));
            }
            for (int i = 0; i < entries.length(); i++) {
                JSONObject entry = entries.optJSONObject(i);
                if (entry == null) continue;
                String playUrl = pickUrl(entry.optJSONArray("videoClarityList"));
                if (TextUtils.isEmpty(playUrl)) {
                    playUrl = pickUrl(entry.optJSONArray("video264ClarityList"));
                }
                if (TextUtils.isEmpty(playUrl)) continue;
                String order = entry.optString("playOrder");
                String epName = order.matches("\\d+") ? "第" + order + "集" : order;
                playList.add(epName + "$" + playUrl);
            }
        }
        item.put("vod_name", TextUtils.isEmpty(name) ? oneId : name);
        item.put("vod_pic", pic);
        item.put("vod_remarks", playList.isEmpty() ? "暂无播放地址" : playList.size() + "集");
        item.put("vod_content", "");
        item.put("vod_play_from", "短剧");
        item.put("vod_play_url", TextUtils.join("#", playList));

        JSONArray arr = new JSONArray();
        arr.put(item);
        JSONObject result = new JSONObject();
        result.put("list", arr);
        return result.toString();
    }

    public String homeContent(boolean z) throws JSONException {
        JSONArray classes = new JSONArray();
        JSONObject recommend = new JSONObject();
        recommend.put("type_id", "推荐");
        recommend.put("type_name", "推荐");
        classes.put(recommend);

        JSONArray tags = null;
        try {
            String response = getRetry(searchUrl("/drama/home/shortVideoTags"));
            if (!TextUtils.isEmpty(response)) {
                tags = new JSONObject(response).optJSONArray("tags");
            }
        } catch (Exception ignored) {
        }
        if (tags == null || tags.length() == 0) {
            // 标签接口挂了也不能让分类栏空白，用固定列表兜底
            for (String tag : FALLBACK_TAGS) {
                JSONObject entry = new JSONObject();
                entry.put("type_id", tag);
                entry.put("type_name", tag);
                classes.put(entry);
            }
        } else {
            for (int i = 0; i < tags.length(); i++) {
                String tag = tags.getString(i);
                JSONObject entry = new JSONObject();
                entry.put("type_id", tag);
                entry.put("type_name", tag);
                classes.put(entry);
            }
        }

        JSONObject result = new JSONObject();
        result.put("class", classes);
        return result.toString();
    }

    public void init(Context context, String str) throws Exception {   // ← 改了
        super.init(context, str);
        this.deviceName = Build.MODEL;
        this.deviceFirm = Build.BRAND;
        Random random = new Random();
        StringBuilder sb = new StringBuilder();
        String chars = "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789";
        for (int i = 0; i < 10; i++) {
            sb.append(chars.charAt(random.nextInt(chars.length())));
        }
        this.clientInfo = md5(sb.toString());
    }

    public String playerContent(String str, String str2, List<String> list) throws JSONException {
        JSONObject result = new JSONObject();
        result.put("parse", 0);
        String url = fixUrl(str2);
        // 兼容旧格式：id 是 videoClarityList 的 base64
        if (!url.startsWith("http")) {
            try {
                JSONArray array = new JSONArray(new String(Base64.decode(str2, Base64.NO_WRAP), StandardCharsets.UTF_8));
                url = pickUrl(array);
            } catch (Exception e) {
                url = "";
            }
        }
        result.put("url", url);
        Map<String, String> headers = new HashMap<>();
        headers.put("User-Agent", "okhttp/5.1.0");
        result.put("header", new JSONObject(headers));
        return result.toString();
    }

    public String searchContent(String str, boolean z) throws JSONException {
        JSONObject body = new JSONObject();
        body.put("audience", "");
        body.put("order", "");
        body.put("page", 1);
        body.put("pageSize", 30);
        body.put("searchWord", str == null ? "" : str.trim());
        body.put("subject", "");
        JSONArray data = null;
        String response = postRetry(body);
        if (!TextUtils.isEmpty(response)) {
            data = new JSONObject(response).optJSONArray("data");
        }
        ArrayList<JSONObject> list = parseList(data);
        JSONObject result = new JSONObject();
        result.put("list", toJSONArray(list));
        return result.toString();
    }
}
