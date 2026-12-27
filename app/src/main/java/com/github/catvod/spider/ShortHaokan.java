package com.github.catvod.spider;

import android.content.Context;
import android.text.TextUtils;
import com.github.catvod.crawler.Spider;
import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

public class ShortHaokan extends Spider {
    private static final String BASE_URL = "https://sv.baidu.com";
    private static final String USER_AGENT = "Mozilla/5.0 (Linux; Android 11; M2012K10C Build/RP1A.200720.011; wv) AppleWebKit/537.36 (KHTML, like Gecko) Version/4.0 Chrome/87.0.4280.141 Mobile Safari/537.36 haokan/7.80.0.18 (Baidu; P1 11)/imoaiX_03_11_C01K2102M/1043677m/5ACDB023CFB9D64743B08E51953F7C76%7CVSAJ32AVA/1/7.80.0.18/780001/1/immersiveMode/modeV4PlusWhite/isFirstInstall/bbqMode/bbqModeV2/blackStyle/isPlaylet Talos/1.8.7";

    private static HashMap<String, String> requestHeaders() {
        HashMap<String, String> headers = new HashMap<>();
        headers.put("User-Agent", USER_AGENT);
        headers.put("Content-Type", "application/x-www-form-urlencoded; charset=utf-8");
        headers.put("Cookie", "BAIDUCUID=giHCu0azv80G8SfQ0avU8gaaH8jfiv86ju2MugiR2i8-k3a35avAa1_mA");
        headers.put("Talos-Module-Version", "1.0.71.1");
        headers.put("Talos-Module-Name", "shortDrama");
        return headers;
    }

    private static HashMap<String, String> form(String key, String value) {
        HashMap<String, String> form = new HashMap<>();
        form.put(key, value);
        return form;
    }

    private static HashMap<String, String> form(String key1, String value1, String key2, String value2) {
        HashMap<String, String> form = form(key1, value1);
        form.put(key2, value2);
        return form;
    }

    private static String httpPostForm(String url, HashMap<String, String> form, HashMap<String, String> headers) {
        HttpURLConnection connection = null;
        try {
            URL requestUrl = new URL(url);
            connection = (HttpURLConnection) requestUrl.openConnection();
            connection.setConnectTimeout(15000);
            connection.setReadTimeout(15000);
            connection.setRequestMethod("POST");
            connection.setDoOutput(true);
            connection.setDoInput(true);
            connection.setInstanceFollowRedirects(false);
            if (headers != null) {
                for (Map.Entry<String, String> entry : headers.entrySet()) {
                    if (entry.getKey() != null && entry.getValue() != null) {
                        connection.setRequestProperty(entry.getKey(), entry.getValue());
                    }
                }
            }
            if (form != null && !form.isEmpty()) {
                StringBuilder body = new StringBuilder();
                boolean first = true;
                for (Map.Entry<String, String> entry : form.entrySet()) {
                    if (!first) {
                        body.append('&');
                    }
                    body.append(URLEncoder.encode(entry.getKey(), StandardCharsets.UTF_8.name()));
                    body.append('=');
                    body.append(URLEncoder.encode(entry.getValue() == null ? "" : entry.getValue(), StandardCharsets.UTF_8.name()));
                    first = false;
                }
                byte[] bytes = body.toString().getBytes(StandardCharsets.UTF_8);
                connection.setRequestProperty("Content-Length", String.valueOf(bytes.length));
                try (OutputStream outputStream = connection.getOutputStream()) {
                    outputStream.write(bytes);
                }
            }
            int statusCode = connection.getResponseCode();
            InputStream inputStream = (statusCode >= 200 && statusCode < 300) ? connection.getInputStream() : connection.getErrorStream();
            if (inputStream == null) {
                return "";
            }
            BufferedReader reader = new BufferedReader(new InputStreamReader(inputStream, StandardCharsets.UTF_8));
            StringBuilder response = new StringBuilder();
            String line;
            while ((line = reader.readLine()) != null) {
                response.append(line);
            }
            return response.toString();
        } catch (Exception e) {
            return "";
        } finally {
            if (connection != null) {
                connection.disconnect();
            }
        }
    }

    private static String findQualityUrl(JSONArray videos, String quality) {
        if (videos == null) {
            return "";
        }
        for (int i = 0; i < videos.length(); i++) {
            JSONObject video = videos.optJSONObject(i);
            if (video == null) {
                continue;
            }
            if (quality.equals(video.optString("key"))) {
                String url = video.optString("url");
                if (!TextUtils.isEmpty(url)) {
                    return url;
                }
            }
        }
        return "";
    }

    private static String extractVideoUrl(JSONArray videos) {
        if (videos == null || videos.length() == 0) {
            return "";
        }
        String url = findQualityUrl(videos, "1080p");
        if (TextUtils.isEmpty(url)) {
            url = findQualityUrl(videos, "sc");
        }
        if (TextUtils.isEmpty(url)) {
            url = findQualityUrl(videos, "sd");
        }
        if (TextUtils.isEmpty(url)) {
            JSONObject first = videos.optJSONObject(0);
            url = first == null ? "" : first.optString("url");
        }
        return url;
    }

    private static JSONObject toVod(JSONObject video) throws JSONException {
        JSONObject item = new JSONObject();
        item.put("vod_id", video.optString("playlet_id"));
        item.put("vod_name", video.optString("playlet_title"));
        item.put("vod_pic", video.optString("playlet_poster"));
        item.put("vod_remarks", video.optString("episodes_num_text"));
        return item;
    }

    private static JSONArray parseVodList(JSONArray videos) throws JSONException {
        JSONArray resultList = new JSONArray();
        if (videos == null) {
            return resultList;
        }
        for (int i = 0; i < videos.length(); i++) {
            JSONObject video = videos.optJSONObject(i);
            if (video == null || TextUtils.isEmpty(video.optString("playlet_id"))) {
                continue;
            }
            resultList.put(toVod(video));
        }
        return resultList;
    }

    public String categoryContent(String str, String str2, boolean z, HashMap<String, String> map) throws JSONException {
        if (map != null && map.get("cateId") != null) {
            str = map.get("cateId");
        }
        int page = 1;
        try {
            page = Integer.parseInt(str2);
        } catch (Exception ignored) {
        }
        if (page <= 0) {
            page = 1;
        }
        HashMap<String, String> params = form("tag_id", str, "rn", "15");
        params.put("pn", String.valueOf(page));
        String response = httpPostForm(BASE_URL + "/haokan/ui-feed/playletTagsFeed?osbranch=a0", params, requestHeaders());
        JSONObject data = new JSONObject(response).getJSONObject("data");
        JSONArray resultList = parseVodList(data.optJSONArray("list"));
        boolean hasMore = data.optInt("has_more", 0) == 1 && resultList.length() > 0;

        JSONObject result = new JSONObject();
        result.put("page", page);
        result.put("pagecount", hasMore ? page + 1 : page);
        result.put("limit", 15);
        result.put("total", hasMore ? (page + 1) * 15 : page * 15);
        result.put("list", resultList);
        return result.toString();
    }

    private static JSONObject fetchDetail(String playletId) {
        // 新接口：vid 传 0 就能直接拿到完整剧集列表，不再需要先查 commonlist
        try {
            String response = httpPostForm(BASE_URL + "/haokan/ui-video/playlet/rec/detail?osbranch=a0",
                    form("vid", "0", "playlet_id", playletId), requestHeaders());
            JSONObject resp = new JSONObject(response);
            if (resp.optInt("status", -1) == 0) {
                JSONObject data = resp.optJSONObject("data");
                if (data != null && data.optJSONArray("vid_list") != null) {
                    return data;
                }
            }
        } catch (Exception ignored) {
        }
        // 兜底：老流程，先用 commonlist 找到第一集的 vid
        try {
            String commonList = String.format(
                    "enable_enter_playlet=0&seek_time=0&hotspot=0&auto_show_hot_point_panel=0&type=playlet&commonlist_id=%s&scene=&vid=&enable_atlas=0&mark_pn=&uk=&ctime=0&from=playlet_new&id=%s&rn=10&pn=1&direction=3",
                    System.currentTimeMillis(),
                    playletId);
            JSONObject commonResponse = new JSONObject(httpPostForm(BASE_URL + "/appui/api?osbranch=a0", form("video/commonlist", commonList), requestHeaders()));
            String videoId = commonResponse.getJSONObject("video/commonlist").getJSONObject("data").getJSONArray("results").getJSONObject(0).getJSONObject("content").getString("vid");
            return new JSONObject(httpPostForm(BASE_URL + "/haokan/ui-video/playlet/rec/detail?osbranch=a0",
                    form("vid", videoId, "playlet_id", playletId), requestHeaders())).getJSONObject("data");
        } catch (Exception e) {
            return null;
        }
    }

    public String detailContent(List<String> list) throws JSONException {
        String playletId = list.get(0);
        JSONObject detail = fetchDetail(playletId);
        JSONObject item = new JSONObject();
        item.put("vod_id", playletId);
        if (detail == null) {
            item.put("vod_name", playletId);
            item.put("vod_play_from", "短剧");
            item.put("vod_play_url", "");
            JSONArray listResult = new JSONArray();
            listResult.put(item);
            JSONObject result = new JSONObject();
            result.put("list", listResult);
            return result.toString();
        }
        item.put("vod_name", detail.optString("playlet_title", playletId));
        item.put("vod_pic", detail.optString("playlet_poster"));
        item.put("vod_content", detail.optString("description"));

        JSONArray episodes = detail.optJSONArray("vid_list");
        ArrayList<String> playUrls = new ArrayList<>();
        if (episodes != null) {
            for (int i = 0; i < episodes.length(); i++) {
                String vid = episodes.optString(i);
                if (TextUtils.isEmpty(vid)) {
                    continue;
                }
                playUrls.add("第" + (i + 1) + "集$" + vid + "|||" + playletId);
            }
        }
        item.put("vod_play_from", "短剧");
        item.put("vod_play_url", TextUtils.join("#", playUrls));

        JSONArray listResult = new JSONArray();
        listResult.put(item);
        JSONObject result = new JSONObject();
        result.put("list", listResult);
        return result.toString();
    }

    public String homeContent(boolean z) throws JSONException {
        String response = httpPostForm(BASE_URL + "/haokan/ui-feed/playletShelfFeed?osbranch=a0", form("from", "feed"), requestHeaders());
        JSONObject data = new JSONObject(response).getJSONObject("data");

        JSONArray categories = new JSONArray();
        JSONArray tags = data.optJSONArray("playlet_tags");
        if (tags != null) {
            for (int i = 0; i < tags.length(); i++) {
                JSONObject tag = tags.getJSONObject(i);
                JSONObject category = new JSONObject();
                category.put("type_id", String.valueOf(tag.optInt("tag_id")));
                category.put("type_name", tag.optString("name"));
                categories.put(category);
            }
        }

        // 首页推荐 = 轮播 + 热播剧第一页
        JSONArray recommend = new JSONArray();
        ArrayList<String> seen = new ArrayList<>();
        JSONArray banner = data.optJSONArray("playlet_banner");
        appendUnique(recommend, seen, parseVodList(banner));
        if (categories.length() > 0) {
            String firstTag = categories.getJSONObject(0).optString("type_id");
            HashMap<String, String> params = form("tag_id", firstTag, "rn", "15");
            params.put("pn", "1");
            try {
                String feed = httpPostForm(BASE_URL + "/haokan/ui-feed/playletTagsFeed?osbranch=a0", params, requestHeaders());
                appendUnique(recommend, seen, parseVodList(new JSONObject(feed).getJSONObject("data").optJSONArray("list")));
            } catch (Exception ignored) {
            }
        }

        JSONObject wrapper = new JSONObject();
        wrapper.put("class", categories);
        wrapper.put("list", recommend);
        return wrapper.toString();
    }

    private static void appendUnique(JSONArray target, ArrayList<String> seen, JSONArray source) throws JSONException {
        for (int i = 0; i < source.length(); i++) {
            JSONObject item = source.getJSONObject(i);
            String id = item.optString("vod_id");
            if (TextUtils.isEmpty(id) || seen.contains(id)) {
                continue;
            }
            seen.add(id);
            target.put(item);
        }
    }

    public void init(Context context, String str) throws Exception {
        super.init(context, str);
    }

    public String playerContent(String str, String str2, List<String> list) throws Exception {
        // 播放 id 形如 "vid|||playletId"
        String vid = str2;
        String playletId = "";
        String[] parts = str2.split("\\|\\|\\|");
        if (parts.length > 0 && !TextUtils.isEmpty(parts[0])) {
            vid = parts[0];
        }
        if (parts.length > 1) {
            playletId = parts[1];
        }

        String relate = "method=post&vid=" + vid + "&immersive_mode=v4_5&tplname=feed_small_video&tag=playlet_talos&tab=detail&external_from=&is_dp_video=0&immersive_square_type=3&video_set_id=" + playletId + "&play_screen_type=1&play_volume_type=2&play_external_device_type=1";
        String url = "";
        for (int i = 0; i < 2 && TextUtils.isEmpty(url); i++) {
            try {
                String response = httpPostForm(BASE_URL + "/appui/api?osbranch=a0", form("video/relate", relate), requestHeaders());
                JSONObject data = new JSONObject(response).getJSONObject("video/relate").getJSONObject("data");
                JSONObject current = data.getJSONObject("cur_video");
                // 新版字段：clarityUrl(1080p/sc/sd)，失败再退到 video_src / play_url
                if (current.has("clarityUrl")) {
                    url = extractVideoUrl(current.optJSONArray("clarityUrl"));
                }
                if (TextUtils.isEmpty(url)) {
                    url = current.optString("video_src");
                }
                if (TextUtils.isEmpty(url)) {
                    url = current.optString("play_url");
                }
            } catch (Exception ignored) {
            }
        }
        // CDN 同时支持 https，强制升级避免 TVBox 拦截明文 http
        if (url.startsWith("http://")) {
            url = "https://" + url.substring(7);
        }

        JSONObject result = new JSONObject();
        result.put("parse", 0);
        result.put("url", url);
        result.put("header", new JSONObject(requestHeaders()));
        return result.toString();
    }

    private static ArrayList<JSONObject> CATALOG;
    private static long CATALOG_TIME;

    /**
     * 好看短剧没有可直连的搜索接口（App 内搜索走百度 Wise H5，需签名），
     * 所以这里把各标签的列表拉下来做本地目录，搜索时按片名匹配。
     */
    private static synchronized ArrayList<JSONObject> catalog() {
        if (CATALOG != null && System.currentTimeMillis() - CATALOG_TIME < 30 * 60 * 1000L) {
            return CATALOG;
        }
        ArrayList<JSONObject> all = new ArrayList<>();
        ArrayList<String> seen = new ArrayList<>();
        try {
            String home = httpPostForm(BASE_URL + "/haokan/ui-feed/playletShelfFeed?osbranch=a0", form("from", "feed"), requestHeaders());
            JSONArray tags = new JSONObject(home).getJSONObject("data").optJSONArray("playlet_tags");
            for (int i = 0; tags != null && i < tags.length(); i++) {
                String tagId = String.valueOf(tags.getJSONObject(i).optInt("tag_id"));
                for (int pn = 1; pn <= 3; pn++) {
                    HashMap<String, String> params = form("tag_id", tagId, "rn", "15");
                    params.put("pn", String.valueOf(pn));
                    JSONObject data;
                    try {
                        data = new JSONObject(httpPostForm(BASE_URL + "/haokan/ui-feed/playletTagsFeed?osbranch=a0", params, requestHeaders())).optJSONObject("data");
                    } catch (Exception e) {
                        break;
                    }
                    JSONArray list = data == null ? null : data.optJSONArray("list");
                    if (list == null || list.length() == 0) {
                        break;
                    }
                    JSONArray items = parseVodList(list);
                    for (int j = 0; j < items.length(); j++) {
                        JSONObject item = items.getJSONObject(j);
                        String id = item.optString("vod_id");
                        if (seen.contains(id)) {
                            continue;
                        }
                        seen.add(id);
                        all.add(item);
                    }
                    if (data.optInt("has_more", 0) != 1) {
                        break;
                    }
                }
            }
        } catch (Exception ignored) {
        }
        if (!all.isEmpty()) {
            CATALOG = all;
            CATALOG_TIME = System.currentTimeMillis();
        }
        return all;
    }

    public String searchContent(String str, String str2) throws JSONException {
        JSONArray resultList = new JSONArray();
        String key = str == null ? "" : str.trim();
        if (!TextUtils.isEmpty(key)) {
            for (JSONObject item : catalog()) {
                if (item.optString("vod_name").contains(key)) {
                    resultList.put(item);
                }
            }
        }
        JSONObject wrapper = new JSONObject();
        wrapper.put("list", resultList);
        return wrapper.toString();
    }

    public String searchContent(String str, boolean z) throws Exception {
        return searchContent(str, "1");
    }

    public String searchContent(String str, boolean z, String str2) throws Exception {
        return searchContent(str, str2);
    }
}
