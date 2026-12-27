package com.github.catvod.spider;

import android.content.Context;
import android.text.TextUtils;
import android.util.Base64;

import com.github.catvod.bean.Class;
import com.github.catvod.bean.Result;
import com.github.catvod.bean.Vod;
import com.github.catvod.crawler.Spider;

import org.json.JSONArray;
import org.json.JSONObject;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;

/**
 * 荐片 TVBox 爬虫
 * 数据源：荐片新版 App（JP-Android/101）的 app-api
 * - 浏览类接口（catalog/works、works/{id}、episodes）明文即可
 * - 播放接口 /api/v1/media/access 要求信封加密：
 *   X-Device-ID + X-JP-Runtime-Authorization + X-JP-Signature(HMAC) + AES-GCM 报文
 */
public class Jianpian extends Spider {

    private static final String API = "https://h5.jianpian.tv";
    private static final String UA = "jianpian-android/101 (Android 12; Pixel 6)";
    private static final MediaType JSON_TYPE = MediaType.parse("application/json; charset=utf-8");
    private static final String CRYPTO_CONTENT_TYPE = "application/vnd.jp.encrypted+json";

    /** 分类：与 App 首页一致，用 catalog 的 category_key */
    private static final String[][] KINDS = {
            {"movie", "电影"}, {"series", "电视剧"}, {"anime", "动漫"}, {"variety", "综艺"},
            {"documentary", "纪录片"}, {"short_drama", "短剧"}, {"sports", "体育"}
    };

    /** 设备身份：随机生成即可（接口 device_enrollment_required=false），一个进程内保持稳定 */
    private static final String DEVICE_ID = UUID.randomUUID().toString();
    private static final byte[] SECRET = randomBytes(32);
    private static final String CREDENTIAL = b64(SECRET);

    private static byte[] reqAuthKey;
    private static byte[] reqBodyKey;
    private static byte[] respBodyKey;

    /** 游标分页缓存：key = "kind:page"，value = 该页返回的 next_cursor */
    private static final Map<String, String> CURSOR = new ConcurrentHashMap<>();

    private final OkHttpClient http = new OkHttpClient.Builder()
            .connectTimeout(12, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .build();

    // ------------------------------------------------------------------ 基础工具

    private static byte[] randomBytes(int len) {
        byte[] bytes = new byte[len];
        new SecureRandom().nextBytes(bytes);
        return bytes;
    }

    /** Android Base64 的 11 = URL_SAFE | NO_WRAP | NO_PADDING，与服务端一致 */
    private static String b64(byte[] bytes) {
        return Base64.encodeToString(bytes, 11);
    }

    private static byte[] unb64(String text) {
        return Base64.decode(text == null ? "" : text, 11);
    }

    private static byte[] sha256(byte[] data) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(data);
        } catch (Exception e) {
            return new byte[0];
        }
    }

    private static byte[] hmac(byte[] key, byte[] data) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key, "HmacSHA256"));
            return mac.doFinal(data);
        } catch (Exception e) {
            return new byte[0];
        }
    }

    private static String hex(byte[] bytes) {
        StringBuilder sb = new StringBuilder();
        for (byte b : bytes) sb.append(String.format("%02x", b));
        return sb.toString();
    }

    private static byte[] gcm(int mode, byte[] key, byte[] iv, byte[] input, byte[] aad) throws Exception {
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(mode, new SecretKeySpec(key, "AES"), new GCMParameterSpec(128, iv));
        cipher.updateAAD(aad);
        return cipher.doFinal(input);
    }

    private static String utf8(byte[] bytes) {
        return new String(bytes, StandardCharsets.UTF_8);
    }

    private static byte[] utf8(String text) {
        return text.getBytes(StandardCharsets.UTF_8);
    }

    /** 由设备 ID 与随机 credential 派生三把密钥，纯本地计算 */
    private static synchronized void ensureKeys() {
        if (reqAuthKey != null) return;
        byte[] hash = sha256(utf8("jp-api-v1\u0000" + DEVICE_ID));
        byte[] master = hmac(hash, utf8(CREDENTIAL));
        reqAuthKey = hmac(master, concat(utf8("jp-api-request-auth-v1"), (byte) 1));
        reqBodyKey = hmac(master, concat(utf8("jp-api-request-body-v1"), (byte) 1));
        respBodyKey = hmac(master, concat(utf8("jp-api-response-body-v1"), (byte) 1));
    }

    private static byte[] concat(byte[] data, byte tail) {
        byte[] out = new byte[data.length + 1];
        System.arraycopy(data, 0, out, 0, data.length);
        out[data.length] = tail;
        return out;
    }

    // ------------------------------------------------------------------ 网络

    private Request.Builder builder(String path) {
        return new Request.Builder()
                .url(API + path)
                .header("User-Agent", UA)
                .header("Accept", "application/json, application/problem+json")
                .header("Cache-Control", "no-cache")
                .header("X-Client-App", "jp")
                .header("X-Client-Platform", "android");
    }

    /** 明文 GET（status / catalog / works / episodes 都走这里） */
    private JSONObject get(String path) {
        try (Response response = http.newCall(builder(path).get().build()).execute()) {
            String body = response.body() == null ? "" : response.body().string();
            if (TextUtils.isEmpty(body)) return null;
            return new JSONObject(body);
        } catch (Exception e) {
            return null;
        }
    }

    /** 加密 POST：AES-GCM 信封 + HMAC 签名，返回解密后的业务 JSON */
    private JSONObject securePost(String path, JSONObject payload) {
        ensureKeys();
        try {
            long ts = System.currentTimeMillis() / 1000;
            byte[] nonce = randomBytes(12);
            String nonceB64 = b64(nonce);
            // 请求 AAD
            String reqAad = "jp-api-request-v1\nPOST\n" + path + "\n" + ts + "\n" + nonceB64 + "\n" + DEVICE_ID;
            byte[] cipher = gcm(Cipher.ENCRYPT_MODE, reqBodyKey, nonce,
                    utf8(payload == null ? "" : payload.toString()), utf8(reqAad));
            JSONObject envelope = new JSONObject();
            envelope.put("v", 1);
            envelope.put("alg", "A256GCM");
            envelope.put("ts", ts);
            envelope.put("data", b64(cipher));
            String envelopeText = envelope.toString();
            // 签名：method/target/ts/nonce/bodyHash
            String signText = "POST\n" + path + "\n" + ts + "\n" + nonceB64 + "\n" + hex(sha256(utf8(envelopeText)));
            Request request = builder(path)
                    .header("Content-Type", CRYPTO_CONTENT_TYPE)
                    .header("X-Device-ID", DEVICE_ID)
                    .header("X-JP-Runtime-Authorization", "Bearer " + CREDENTIAL)
                    .header("X-JP-Crypto-Version", "1")
                    .header("X-JP-Accept-Business-Status", "body")
                    .header("X-JP-Timestamp", String.valueOf(ts))
                    .header("X-JP-Nonce", nonceB64)
                    .header("X-JP-Signature", b64(hmac(reqAuthKey, utf8(signText))))
                    .post(RequestBody.create(JSON_TYPE, envelopeText))
                    .build();
            try (Response response = http.newCall(request).execute()) {
                int code = response.code();
                String body = response.body() == null ? "" : response.body().string();
                if (TextUtils.isEmpty(body)) return null;
                JSONObject json = new JSONObject(body);
                if (!"A256GCM".equals(json.optString("alg"))) return json;
                String respAad = "jp-api-response-v1\nPOST\n" + path + "\n" + code + "\n" + ts + "\n" + nonceB64 + "\n" + DEVICE_ID;
                byte[] plain = gcm(Cipher.DECRYPT_MODE, respBodyKey, unb64(json.optString("nonce")),
                        unb64(json.optString("data")), utf8(respAad));
                return new JSONObject(utf8(plain));
            }
        } catch (Exception e) {
            e.printStackTrace();
            return null;
        }
    }

    /** 加密 GET：无请求体，只做签名（线路列表用） */
    private JSONObject secureGet(String path) {
        ensureKeys();
        try {
            long ts = System.currentTimeMillis() / 1000;
            byte[] nonce = randomBytes(12);
            String nonceB64 = b64(nonce);
            String signText = "GET\n" + path + "\n" + ts + "\n" + nonceB64 + "\n" + hex(sha256(new byte[0]));
            Request request = builder(path)
                    .header("X-Device-ID", DEVICE_ID)
                    .header("X-JP-Runtime-Authorization", "Bearer " + CREDENTIAL)
                    .header("X-JP-Crypto-Version", "1")
                    .header("X-JP-Accept-Business-Status", "body")
                    .header("X-JP-Timestamp", String.valueOf(ts))
                    .header("X-JP-Nonce", nonceB64)
                    .header("X-JP-Signature", b64(hmac(reqAuthKey, utf8(signText))))
                    .get()
                    .build();
            try (Response response = http.newCall(request).execute()) {
                int code = response.code();
                String body = response.body() == null ? "" : response.body().string();
                if (TextUtils.isEmpty(body)) return null;
                JSONObject json = new JSONObject(body);
                if (!"A256GCM".equals(json.optString("alg"))) return json;
                String respAad = "jp-api-response-v1\nGET\n" + path + "\n" + code + "\n" + ts + "\n" + nonceB64 + "\n" + DEVICE_ID;
                byte[] plain = gcm(Cipher.DECRYPT_MODE, respBodyKey, unb64(json.optString("nonce")),
                        unb64(json.optString("data")), utf8(respAad));
                return new JSONObject(utf8(plain));
            }
        } catch (Exception e) {
            e.printStackTrace();
            return null;
        }
    }

    // ------------------------------------------------------------------ 数据转换

    private List<Vod> parseItems(JSONArray items) {
        ArrayList<Vod> list = new ArrayList<>();
        if (items == null) return list;
        for (int i = 0; i < items.length(); i++) {
            JSONObject item = items.optJSONObject(i);
            if (item == null) continue;
            String id = item.optString("id");
            String name = item.optString("title");
            if (TextUtils.isEmpty(id) || TextUtils.isEmpty(name)) continue;
            String remarks = item.optString("remarks");
            if (TextUtils.isEmpty(remarks)) remarks = item.optString("year");
            list.add(new Vod(id, name, item.optString("poster_url"), remarks));
        }
        return list;
    }

    /** 目录：category 为空取混合热播流；sort 支持 popular/latest；page>1 依赖上一页的 next_cursor */
    private JSONObject catalog(String kind, int page, String sort) {
        String scope = (kind == null ? "" : kind) + ":" + (sort == null ? "" : sort);
        StringBuilder path = new StringBuilder("/api/v1/catalog/works?page_size=30");
        if (!TextUtils.isEmpty(kind)) path.append("&category=").append(kind);
        if (!TextUtils.isEmpty(sort)) path.append("&sort=").append(sort);
        if (page > 1) {
            String cursor = CURSOR.get(scope + ":" + (page - 1));
            if (TextUtils.isEmpty(cursor)) return null; // 已到末页
            path.append("&cursor=").append(cursor);
        }
        JSONObject data = get(path.toString());
        if (data != null) {
            String next = data.optString("next_cursor");
            if (!TextUtils.isEmpty(next) && !"null".equals(next)) CURSOR.put(scope + ":" + page, next);
        }
        return data;
    }

    private JSONObject catalog(String kind, int page) {
        return catalog(kind, page, null);
    }

    // ------------------------------------------------------------------ Spider 接口

    @Override
    public void init(Context context, String extend) {
        ensureKeys();
    }

    @Override
    public String homeContent(boolean filter) {
        ArrayList<Class> classes = new ArrayList<>();
        for (String[] kind : KINDS) classes.add(new Class(kind[0], kind[1]));
        // App 首页的影片分散在「热播流 + 最新 + 排行」里，全部合并去重
        LinkedHashMap<String, Vod> merged = new LinkedHashMap<>();
        collect(merged, catalog("", 1, "popular"));
        JSONObject home = get("/api/v1/home");
        if (home != null) {
            collect(merged, home.optJSONArray("latest"));
            collect(merged, home.optJSONArray("ranking"));
        }
        return Result.string(classes, new ArrayList<>(merged.values()));
    }

    private void collect(LinkedHashMap<String, Vod> target, JSONObject data) {
        if (data != null) collect(target, data.optJSONArray("items"));
    }

    private void collect(LinkedHashMap<String, Vod> target, JSONArray items) {
        if (items == null) return;
        for (int i = 0; i < items.length(); i++) {
            JSONObject item = items.optJSONObject(i);
            if (item == null) continue;
            String id = item.optString("id");
            String name = item.optString("title");
            if (TextUtils.isEmpty(id) || TextUtils.isEmpty(name) || target.containsKey(id)) continue;
            String remarks = item.optString("remarks");
            if (TextUtils.isEmpty(remarks)) remarks = item.optString("year");
            target.put(id, new Vod(id, name, item.optString("poster_url"), remarks));
        }
    }

    @Override
    public String categoryContent(String tid, String pg, boolean filter, HashMap<String, String> extend) {
        int page;
        try {
            page = Integer.parseInt(pg);
        } catch (Exception e) {
            page = 1;
        }
        if (page < 1) page = 1;
        String kind = tid == null ? "" : tid;
        String sort = null;
        if (extend != null) {
            if (!TextUtils.isEmpty(extend.get("kind"))) kind = extend.get("kind");
            if (!TextUtils.isEmpty(extend.get("sort"))) sort = extend.get("sort");
        }
        JSONObject data = catalog(kind, page, sort == null ? "popular" : sort);
        List<Vod> list = data == null ? new ArrayList<>() : parseItems(data.optJSONArray("items"));
        boolean hasNext = data != null && !TextUtils.isEmpty(data.optString("next_cursor"))
                && !"null".equals(data.optString("next_cursor"));
        return Result.string(page, hasNext ? page + 1 : page, 30, 0, list);
    }

    @Override
    public String detailContent(List<String> ids) {
        if (ids == null || ids.isEmpty()) return Result.error("参数错误");
        String id = ids.get(0);
        JSONObject data = get("/api/v1/works/" + id);
        if (data == null) return Result.error("详情获取失败");
        Vod vod = new Vod();
        vod.setVodId(id);
        vod.setVodName(data.optString("title"));
        vod.setVodPic(data.optString("poster_url"));
        vod.setVodRemarks(data.optString("remarks"));
        vod.setVodYear(data.optString("year"));
        vod.setVodArea(data.optString("area"));
        vod.setVodContent(data.optString("summary"));
        StringBuilder actors = new StringBuilder();
        JSONArray credits = data.optJSONArray("credits");
        if (credits != null) {
            for (int i = 0; i < credits.length(); i++) {
                JSONObject c = credits.optJSONObject(i);
                if (c == null || !"actor".equals(c.optString("role"))) continue;
                if (actors.length() > 0) actors.append(",");
                actors.append(c.optString("name"));
            }
        }
        if (actors.length() > 0) vod.setVodActor(actors.toString());

        // App 详情页可以切换多条线路，这里把每条线路都做成一个播放源
        ArrayList<String> froms = new ArrayList<>();
        ArrayList<String> sources = new ArrayList<>();
        JSONObject linesData = secureGet("/api/v1/works/" + id + "/media-lines");
        JSONArray lines = linesData == null ? null : linesData.optJSONArray("items");
        if (lines == null || lines.length() == 0) {
            lines = new JSONArray();
            JSONObject fallback = new JSONObject();
            try {
                fallback.put("key", "");
                fallback.put("name", "荐片");
            } catch (Exception ignored) {
            }
            lines.put(fallback);
        }
        for (int i = 0; i < lines.length(); i++) {
            JSONObject line = lines.optJSONObject(i);
            if (line == null) continue;
            String lineKey = line.optString("key");
            String lineName = line.optString("name");
            if (TextUtils.isEmpty(lineName)) lineName = "线路" + (i + 1);
            String epsPath = "/api/v1/works/" + id + "/episodes?page=1&page_size=500";
            if (!TextUtils.isEmpty(lineKey)) epsPath = epsPath + "&line_key=" + lineKey;
            JSONObject eps = get(epsPath);
            JSONArray items = eps == null ? null : eps.optJSONArray("items");
            ArrayList<String> plays = new ArrayList<>();
            if (items != null) {
                for (int j = 0; j < items.length(); j++) {
                    JSONObject ep = items.optJSONObject(j);
                    if (ep == null) continue;
                    String epKey = ep.optString("key");
                    if (TextUtils.isEmpty(epKey)) continue;
                    String epName = ep.optString("name");
                    if (TextUtils.isEmpty(epName)) epName = "第" + (j + 1) + "集";
                    plays.add(epName + "$" + id + "|" + lineKey + "|" + epKey);
                }
            }
            if (plays.isEmpty()) plays.add("正片$" + id + "|" + lineKey + "|1");
            froms.add(lineName);
            sources.add(TextUtils.join("#", plays));
        }
        vod.setVodPlayFrom(TextUtils.join("$$$", froms));
        vod.setVodPlayUrl(TextUtils.join("$$$", sources));
        return Result.string(vod);
    }

    @Override
    public String playerContent(String flag, String id, List<String> vipFlags) {
        String raw = id == null ? "" : id;
        String[] parts = raw.split("\\|");
        String workId = parts.length > 0 ? parts[0] : raw;
        String lineKey = parts.length >= 3 ? parts[1] : "";
        String episodeKey = parts.length >= 3 ? parts[2] : (parts.length == 2 ? parts[1] : "1");
        JSONObject payload = new JSONObject();
        try {
            payload.put("work_id", Long.parseLong(workId));
            payload.put("episode_key", episodeKey);
            if (!TextUtils.isEmpty(lineKey)) payload.put("preferred_line_key", lineKey);
        } catch (Exception e) {
            e.printStackTrace();
        }
        JSONObject result = securePost("/api/v1/media/access", payload);
        String url = result == null ? "" : result.optString("url");
        if (TextUtils.isEmpty(url)) return Result.error("播放地址获取失败");
        JSONObject headers = new JSONObject();
        try {
            headers.put("User-Agent", UA);
            headers.put("Referer", API + "/");
        } catch (Exception ignored) {
        }
        JSONObject back = new JSONObject();
        try {
            back.put("parse", 0);
            back.put("url", url.replace("http://", "https://"));
            back.put("header", headers);
        } catch (Exception e) {
            e.printStackTrace();
        }
        return back.toString();
    }

    @Override
    public String searchContent(String key, boolean quick) {
        // 新版接口未开放搜索（/api/v1/search 返回 404），配置里已关闭搜索
        return Result.string(new ArrayList<>());
    }
}
