package com.github.catvod.spider;

import android.content.Context;
import android.text.TextUtils;
import android.util.Base64;

import com.github.catvod.bean.Result;
import com.github.catvod.crawler.Spider;
import com.github.catvod.net.OkHttp;

import java.net.URLEncoder;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

import org.json.JSONArray;
import org.json.JSONObject;

/**
 * 云帧享 / 秒播影视 (baiyunvideo)
 *
 * 2026-12 适配:
 * 1. 服务端 /cache/zhaopian、/cache/videos 已改为密文下发且密钥轮换, 分类与详情不再依赖解密,
 *    统一走 /vc/api/search/{关键词}/{page}.json (明文, 50 条/页).
 * 2. 关键词必须 URL 编码, 否则含空格时会抛异常导致搜索为空.
 * 3. host / img / version / key 均支持 ext 覆盖, 不再写死.
 * 4. /vc/api/video/playurl 当前返回 code=10301 (版本不再支持), 只在成功时返回播放地址,
 *    避免把服务端返回的占位广告 m3u8 当成正片播放.
 */
public class YunZhenXiang extends Spider {

    /** 硬编码 AES-256 key 兜底 (已失效, 仅保留以兼容仍返回明文密文的旧节点) */
    private static final String AES_KEY = "qvn1u7FCfu8uao9oi80i8uVHVS8Dxih7";

    private static final String DEFAULT_HOST = "https://js.trgfd.cn";
    private static final String DEFAULT_IMG = "https://img.zqykfz.cn";
    private static final String DEFAULT_VERSION = "2.8.0";
    private static final int PAGE_SIZE = 50;

    private String textURL = "";
    private String resourceURL = "";
    private String version = DEFAULT_VERSION;
    private String aesKey = "";
    private final Map<String, String> headers = new HashMap<>();
    private volatile boolean initialized = false;
    private String ext = "";

    /**
     * AES-256-GCM 解密
     * base64 → nonce(12) + ciphertext + authTag(16)
     * Java AES/GCM/NoPadding: 把 ciphertext+tag 一起传给 doFinal()
     *
     * 注意: 服务端返回的密文解密后, JSON 尾部可能有垃圾数据 (padding 或额外字节),
     * 需截断到最后一个 '}' 位置才能被 JSONObject 正确解析.
     */
    private String decrypt(String str) {
        try {
            if (aesKey == null || aesKey.isEmpty()) aesKey = AES_KEY;
            byte[] data = Base64.decode(str.trim(), 0);
            byte[] nonce = Arrays.copyOfRange(data, 0, 12);
            // doFinal 必须传 ciphertext + tag (最后16字节)
            byte[] ciphertextWithTag = Arrays.copyOfRange(data, 12, data.length);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE,
                    new SecretKeySpec(aesKey.getBytes("UTF-8"), "AES"),
                    new GCMParameterSpec(128, nonce));
            String plain = new String(cipher.doFinal(ciphertextWithTag), "UTF-8");
            // 截断到最后一个 '}' — 服务端密文末尾带 padding 垃圾数据
            int end = plain.lastIndexOf('}');
            if (end >= 0) return plain.substring(0, end + 1);
            return plain;
        } catch (Exception e) {
            return "";
        }
    }

    private String fetch(String url, Map<String, String> extra) {
        if (url == null || url.isEmpty()) return null;
        Map<String, String> h = new HashMap<>(headers);
        if (extra != null) h.putAll(extra);
        String result = OkHttp.string(url, h);
        return TextUtils.isEmpty(result) ? null : result;
    }

    /** 接口路径里的关键词必须编码, 否则空格会直接抛异常 */
    private String encode(String str) {
        try {
            return URLEncoder.encode(str, "UTF-8").replace("+", "%20");
        } catch (Exception e) {
            return str;
        }
    }

    private String searchUrl(String key, String page) {
        return String.format("%s/vc/api/search/%s/%s.json", textURL, encode(key), page);
    }

    private synchronized void ensureInit() {
        if (initialized) return;
        try {
            String json = ext;
            if (json != null && !json.trim().isEmpty()) {
                if (json.startsWith("http") && !json.trim().startsWith("{")) {
                    json = fetch(json, null);
                }
                if (json != null && json.trim().startsWith("{")) {
                    JSONObject obj = new JSONObject(json);
                    if (obj.has("index_url")) {
                        String indexJson = fetch(obj.optString("index_url"), null);
                        if (indexJson != null && !indexJson.isEmpty()) {
                            JSONObject index = new JSONObject(indexJson);
                            JSONObject app = index.optJSONObject("app");
                            if (app != null) {
                                textURL = app.optString("textURL", textURL);
                                resourceURL = app.optString("resourceURL", resourceURL);
                            }
                            JSONArray qudao = index.optJSONArray("qudao");
                            if (qudao != null && qudao.length() > 0) {
                                version = qudao.getJSONObject(0).optString("banben", version);
                            }
                        }
                    }
                    if (obj.has("host")) textURL = obj.optString("host");
                    if (obj.has("img")) resourceURL = obj.optString("img");
                    if (obj.has("version")) version = obj.optString("version");
                    if (obj.has("key")) {
                        aesKey = obj.optString("key");
                    } else if (obj.has("key_api")) {
                        String keyApi = obj.optString("key_api");
                        long time = System.currentTimeMillis() / 1000;
                        String sign = md5("TvBoxSuperSecret" + time);
                        Map<String, String> signHeaders = new HashMap<>();
                        signHeaders.put("X-Spider-Time", String.valueOf(time));
                        signHeaders.put("X-Spider-Sign", sign);
                        String keyResp = fetch(keyApi, signHeaders);
                        if (keyResp != null && !keyResp.trim().isEmpty()) {
                            String key = keyResp.trim();
                            if (key.startsWith("{")) {
                                key = new JSONObject(key).optString("key", "");
                            }
                            aesKey = key;
                        }
                    }
                }
            }
        } catch (Exception ignored) {
        }
        // 兜底
        if (TextUtils.isEmpty(aesKey)) aesKey = AES_KEY;
        if (TextUtils.isEmpty(textURL)) textURL = DEFAULT_HOST;
        if (TextUtils.isEmpty(resourceURL)) resourceURL = DEFAULT_IMG;
        if (TextUtils.isEmpty(version)) version = DEFAULT_VERSION;
        initialized = true;
    }

    private JSONArray parseArray(String str) {
        if (TextUtils.isEmpty(str)) return new JSONArray();
        try {
            return new JSONArray(str.trim());
        } catch (Exception e) {
            // 密文或错误页, 按无数据处理
            return new JSONArray();
        }
    }

    private JSONObject toVod(JSONObject item) {
        try {
            JSONObject vod = new JSONObject();
            String id = item.optString("videoId");
            String name = item.optString("videoName");
            vod.put("vod_id", name.isEmpty() ? id : id + "@@" + name);
            vod.put("vod_name", name);
            String pic = item.optString("fengmiantu");
            if (!pic.startsWith("http")) pic = resourceURL + pic;
            vod.put("vod_pic", pic);
            vod.put("vod_remarks", item.optString("serialDesc"));
            JSONObject style = new JSONObject();
            style.put("type", "movie");
            style.put("ratio", 0.75d);
            vod.put("style", style);
            return vod;
        } catch (Exception e) {
            return new JSONObject();
        }
    }

    private String buildList(JSONArray arr, int page) {
        try {
            JSONObject result = new JSONObject();
            JSONArray list = new JSONArray();
            for (int i = 0; i < arr.length(); i++) {
                JSONObject item = arr.optJSONObject(i);
                if (item != null) list.put(toVod(item));
            }
            result.put("list", list);
            result.put("page", page);
            result.put("pagecount", list.length() > 0 ? page + 1 : page);
            result.put("limit", PAGE_SIZE);
            result.put("total", 9999);
            return result.toString();
        } catch (Exception e) {
            return "{}";
        }
    }

    private String md5(String str) {
        try {
            byte[] digest = MessageDigest.getInstance("MD5").digest(str.getBytes("UTF-8"));
            StringBuilder sb = new StringBuilder();
            for (byte b : digest) {
                String hex = Integer.toHexString(b & 255);
                if (hex.length() == 1) sb.append("0");
                sb.append(hex);
            }
            return sb.toString();
        } catch (Exception e) {
            return "";
        }
    }

    @Override
    public String categoryContent(String tid, String pg, boolean filter, HashMap<String, String> extend) {
        ensureInit();
        if (TextUtils.isEmpty(textURL)) return "{}";
        int page;
        try { page = Integer.parseInt(pg); } catch (Exception e) { page = 1; }
        // /cache/zhaopian 已改为密文下发, 分类统一用搜索接口按分类名检索
        return searchContent(tid, false, String.valueOf(page));
    }

    /** 原详情接口还在, 但返回密文; 解不开时返回 null 交给搜索兜底 */
    private JSONObject detailFromCache(String id) {
        try {
            String url = String.format("%s/cache/videos/%d/%s.json?version=%s&baoming=com.baiyunvideo.app&channel=fenxiang",
                    textURL, Integer.parseInt(id) / 1000, id, version);
            String resp = fetch(url, null);
            if (TextUtils.isEmpty(resp)) return null;
            String plain = decrypt(resp.trim());
            if (TextUtils.isEmpty(plain) || !plain.trim().startsWith("{")) return null;

            JSONObject data = new JSONObject(plain);
            JSONObject vod = new JSONObject();
            vod.put("vod_id", id);
            vod.put("vod_name", data.optString("videoName"));
            String pic = data.optString("fengmiantu");
            if (!pic.startsWith("http")) pic = resourceURL + pic;
            vod.put("vod_pic", pic);
            vod.put("type_name", data.optString("class"));
            vod.put("vod_remarks", data.optString("remarks"));
            vod.put("vod_content", String.format("主演：%s\n地区：%s\n简介：%s",
                    data.optString("actor", "未知"),
                    data.optString("region", ""),
                    data.optString("blurb", "")));
            vod.put("vod_year", data.optString("year"));
            vod.put("vod_area", data.optString("region"));
            vod.put("vod_actor", data.optString("actor"));
            vod.put("vod_director", data.optString("director"));
            vod.put("vod_play_from", "云帧享");

            JSONArray playUrlList = data.optJSONArray("playUrlList");
            ArrayList<String> episodes = new ArrayList<>();
            if (playUrlList != null) {
                for (int i = 0; i < playUrlList.length(); i++) {
                    JSONObject ep = playUrlList.getJSONObject(i);
                    episodes.add(String.format("%s$%s@@%s@@%d",
                            ep.optString("name", "第" + (i + 1) + "集"), id, ep.optString("ji"), i));
                }
            }
            if (episodes.isEmpty()) episodes = buildEpisodes(id, episodeCount(data.optString("remarks")));
            vod.put("vod_play_url", TextUtils.join("#", episodes));
            return vod;
        } catch (Exception e) {
            return null;
        }
    }

    /** 用搜索接口按片名回填详情并生成剧集列表 */
    private JSONObject detailFromSearch(String id, String name) {
        try {
            JSONArray arr = parseArray(fetch(searchUrl(name, "1"), null));
            JSONObject item = null;
            for (int i = 0; i < arr.length(); i++) {
                JSONObject it = arr.optJSONObject(i);
                if (it != null && id.equals(it.optString("videoId"))) {
                    item = it;
                    break;
                }
            }
            if (item == null) return null;

            JSONObject vod = new JSONObject();
            vod.put("vod_id", id + "@@" + name);
            vod.put("vod_name", item.optString("videoName", name));
            String pic = item.optString("fengmiantu");
            if (!pic.startsWith("http")) pic = resourceURL + pic;
            vod.put("vod_pic", pic);
            vod.put("type_name", item.optString("typeName"));
            vod.put("vod_remarks", item.optString("serialDesc"));
            vod.put("vod_year", item.optString("year"));
            vod.put("vod_area", item.optString("region"));
            vod.put("vod_actor", item.optString("yanyuan"));
            vod.put("vod_content", String.format("主演：%s\n地区：%s\n类型：%s\n简介：%s",
                    item.optString("yanyuan", "未知"),
                    item.optString("region", ""),
                    item.optString("class", ""),
                    item.optString("blurb", "")));
            vod.put("vod_play_from", "云帧享");
            vod.put("vod_play_url", TextUtils.join("#",
                    buildEpisodes(id, episodeCount(item.optString("serialDesc")))));
            return vod;
        } catch (Exception e) {
            return null;
        }
    }

    /** "全46集" / "更新至12集" → 46 / 12; 取不到时按 1 集处理 */
    private int episodeCount(String desc) {
        if (TextUtils.isEmpty(desc)) return 1;
        Matcher m = Pattern.compile("(\\d+)").matcher(desc);
        int max = 0;
        while (m.find()) {
            try {
                max = Math.max(max, Integer.parseInt(m.group(1)));
            } catch (Exception ignored) {
            }
        }
        return max <= 0 ? 1 : Math.min(max, 500);
    }

    private ArrayList<String> buildEpisodes(String id, int count) {
        ArrayList<String> episodes = new ArrayList<>();
        for (int i = 1; i <= count; i++) {
            episodes.add(String.format("第%d集$%s@@%d@@%d", i, id, i, i - 1));
        }
        return episodes;
    }

    @Override
    public String detailContent(List<String> ids) {
        ensureInit();
        if (TextUtils.isEmpty(textURL) || ids == null || ids.isEmpty()) {
            return Result.string(new ArrayList<>());
        }
        String raw = ids.get(0);
        if (TextUtils.isEmpty(raw)) return Result.string(new ArrayList<>());

        String id = raw;
        String name = "";
        int sep = raw.indexOf("@@");
        if (sep > 0) {
            id = raw.substring(0, sep);
            name = raw.substring(sep + 2);
        }

        JSONObject vod = detailFromCache(id);
        if (vod == null && !TextUtils.isEmpty(name)) vod = detailFromSearch(id, name);
        if (vod == null) return Result.string(new ArrayList<>());

        try {
            JSONObject result = new JSONObject();
            JSONArray list = new JSONArray();
            list.put(vod);
            result.put("list", list);
            return result.toString();
        } catch (Exception e) {
            return Result.string(new ArrayList<>());
        }
    }

    @Override
    public String homeContent(boolean filter) {
        ensureInit();
        try {
            JSONObject result = new JSONObject();
            JSONArray classes = new JSONArray();
            // 对齐 App channels (底部 Tab): 剧集 / 电影 / 综艺 / 动漫 / 少儿 / 纪录片
            String[] types = {"剧集", "电影", "综艺", "动漫", "少儿", "纪录片"};
            for (String type : types) {
                JSONObject cls = new JSONObject();
                cls.put("type_name", type);
                cls.put("type_id", type);
                classes.put(cls);
            }
            result.put("class", classes);
            return result.toString();
        } catch (Exception e) {
            return "{}";
        }
    }

    @Override
    public String homeVideoContent() {
        ensureInit();
        try {
            JSONArray list = new JSONArray();
            Set<String> seen = new HashSet<>();
            // 搜索接口按关键词检索, 用多组关键词拼首页推荐
            for (String key : new String[]{"电影", "电视剧"}) {
                JSONArray arr = parseArray(fetch(searchUrl(key, "1"), null));
                for (int i = 0; i < arr.length() && list.length() < PAGE_SIZE; i++) {
                    JSONObject item = arr.optJSONObject(i);
                    if (item == null) continue;
                    if (!seen.add(item.optString("videoId"))) continue;
                    list.put(toVod(item));
                }
                if (list.length() >= PAGE_SIZE) break;
            }
            JSONObject result = new JSONObject();
            result.put("list", list);
            return result.toString();
        } catch (Exception e) {
            return Result.string(new ArrayList<>());
        }
    }

    @Override
    public void init(Context context, String extend) {
        try { super.init(context, extend); } catch (Exception ignored) {}
        this.ext = extend;
        headers.put("User-Agent", "Mozilla/5.0 (Linux; Android 10; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/118.0.0.0 Mobile Safari/537.36");
        headers.put("Accept-Language", "zh-CN,zh;q=0.9");
    }

    @Override
    public String playerContent(String flag, String id, List<String> vipFlags) {
        ensureInit();
        if (TextUtils.isEmpty(aesKey)) aesKey = AES_KEY;
        Map<String, String> header = new HashMap<>();
        header.put("User-Agent", headers.get("User-Agent"));
        try {
            String[] parts = id.split("@@");
            if (parts.length < 3) return Result.get().url("").parse(0).header(header).string();

            String sid = parts[0];
            String ji = parts[1];
            String jiIndex = parts[2];

            StringBuilder sb = new StringBuilder();
            Random random = new Random();
            for (int i = 0; i < 16; i++) {
                sb.append("abcdefghijklmnopqrstuvwxyz0123456789".charAt(random.nextInt(36)));
            }
            String androidId = sb.toString();
            String vuk = md5(sid + aesKey);

            String url = String.format("%s/vc/api/video/playurl?sid=%s&ji=%s&jiIndex=%s&t=0&y=0&isjiid=1&androidId=%s&version=%s&baoming=com.baiyunvideo.app&channel=fenxiang",
                    textURL, sid, ji, jiIndex, androidId, version);

            Map<String, String> playHeaders = new HashMap<>();
            playHeaders.put("vuk", vuk);
            String resp = fetch(url, playHeaders);
            String playUrl = "";
            if (!TextUtils.isEmpty(resp)) {
                JSONObject json = new JSONObject(resp);
                int code = json.optInt("code", 0);
                // 非成功状态 (如 10301 版本不再支持) 时 data.url 是占位广告, 不能播
                if (code == 0 || code == 200) {
                    JSONObject data = json.optJSONObject("data");
                    if (data != null) playUrl = data.optString("url", "");
                }
            }
            return Result.get().url(playUrl).parse(0).header(header).string();
        } catch (Exception e) {
            return Result.get().url("").parse(0).header(header).string();
        }
    }

    @Override
    public String searchContent(String key, boolean quick) {
        return searchContent(key, quick, "1");
    }

    @Override
    public String searchContent(String key, boolean quick, String pg) {
        ensureInit();
        if (TextUtils.isEmpty(textURL)) return "{}";
        try {
            int page;
            try { page = Integer.parseInt(pg); } catch (Exception e) { page = 1; }
            return buildList(parseArray(fetch(searchUrl(key, String.valueOf(page)), null)), page);
        } catch (Exception e) {
            return "{}";
        }
    }
}
