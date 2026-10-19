package com.github.catvod.spider;

import android.content.Context;
import android.text.TextUtils;

import com.github.catvod.bean.Class;
import com.github.catvod.bean.Result;
import com.github.catvod.bean.Vod;
import com.github.catvod.crawler.Spider;

import org.json.JSONArray;
import org.json.JSONObject;

import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

import okhttp3.ConnectionPool;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;

/**
 * 懂片帝 (dongpian.ai) 专用爬虫 v5
 *
 * 播放链路（两条）：
 *   ① 普通资源站线路（免费直链）：
 *      GET /v1/playback/resolve/{ep_token} → line_options
 *      挑 resolve_required=false + url_kind=m3u8 → URL 直接是真实 CDN m3u8
 *
 *   ② 官方线路（字节/西瓜等源）：
 *      GET /v1/playback/resolve/{ep_token} → line_options
 *      挑 resolve_required=true + url_kind=resolve_ticket → url 是 "resolve://ticket"
 *      POST /v1/playback/resolve-line?view=compact  body={"ticket": "<resolve:// 后面的 ticket"}
 *      → 返回 line.url 是真实 mp4 直链（ByteImg CDN）
 *
 * 搜索：原生搜索接口 /v1/browse/catalog?q=<keyword>&limit=50&page=N
 * 注意：search= 参数在当前后端已失效，只有 q= 生效。
 *
 * v5 改动：
 *   - 显示全部线路（不再 TOP 限制）
 *   - 搜索改用原生 q= 搜索，一页拿到全部匹配
 */
public class Dongpian extends Spider {

    private static final String SITE = "https://dongpian.ai";

    // 前端逆向的 HMAC-SHA256 签名密钥
    private static final String SIGN_SECRET = "8b9a908a05eac640e1ee06f52acaa741bfe4ba9e004eeffdbeb635e532e06666";

    private static final Map<String, String> CLIENT_HEADERS = new HashMap<>();
    static {
        CLIENT_HEADERS.put("x-ai-movie-client-name", "movie-search-frontend");
        CLIENT_HEADERS.put("x-ai-movie-client-version", "1.0.0");
        CLIENT_HEADERS.put("x-ai-movie-build-version", "dongpiandi-v2026.09.14.12-8ea8477c2120-web");
        CLIENT_HEADERS.put("x-ai-movie-protocol-version", "2026-07-05.library-v2.playback-v1");
    }

    private static final List<String> KIND_IDS   = Arrays.asList("series", "movie", "anime", "variety", "short_drama");
    private static final List<String> KIND_NAMES = Arrays.asList("电视剧", "电影", "动漫", "综艺", "短剧");

    /** 每集展示的最大线路数（足够大，覆盖所有 kind 的全部线路） */
    private static final int MAX_PROVIDERS = 64;
    /** 官方线路上限 */
    private static final int MAX_OFFICIAL = 6;

    /** 并发请求线程数 */
    private static final int RESOLVE_THREADS = 12;
    /** 单请求超时（秒） */
    private static final int REQUEST_TIMEOUT_SEC = 10;
    /** 全集并发请求总超时（秒） */
    private static final int RESOLVE_TOTAL_TIMEOUT_SEC = 120;
    /** 搜索每页数量（后端上限 50） */
    private static final int SEARCH_PAGE_LIMIT = 50;

    /** 带连接池的签名请求客户端 */
    private final OkHttpClient client = new OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .connectionPool(new ConnectionPool(10, 5, TimeUnit.MINUTES))
            .build();

    private final SecureRandom random = new SecureRandom();

    // ==================== Spider 接口 ====================

    @Override
    public void init(Context context, String extend) {}

    @Override
    public String homeContent(boolean filter) {
        ArrayList<Class> classes = new ArrayList<>();
        for (int i = 0; i < KIND_IDS.size(); i++) {
            classes.add(new Class(KIND_IDS.get(i), KIND_NAMES.get(i)));
        }
        try {
            return Result.string(classes, new JSONObject());
        } catch (Exception e) {
            return Result.string(classes, new ArrayList<Vod>());
        }
    }

    @Override
    public String homeVideoContent() {
        ArrayList<Vod> list = new ArrayList<>();
        try {
            String resp = get(SITE + "/v1/feed/home");
            JSONObject root = new JSONObject(resp);
            JSONArray sections = root.optJSONArray("sections");
            if (sections == null) return Result.string(list);

            for (int i = 0; i < sections.length(); i++) {
                JSONObject sec = sections.optJSONObject(i);
                JSONArray cards = sec == null ? null : sec.optJSONArray("cards");
                if (cards == null) continue;
                for (int j = 0; j < cards.length(); j++) {
                    JSONObject card = cards.optJSONObject(j);
                    if (card != null) list.add(parseCard(card));
                }
            }
        } catch (Exception ignored) {}
        return Result.string(list);
    }

    @Override
    public String categoryContent(String tid, String pg, boolean filter, HashMap<String, String> extend) {
        ArrayList<Vod> list = new ArrayList<>();
        if (TextUtils.isEmpty(pg)) pg = "1";
        try {
            StringBuilder url = new StringBuilder(SITE);
            url.append("/v1/browse/catalog?page=").append(pg);
            url.append("&limit=20");
            url.append("&sort=updated_desc");
            if (!TextUtils.isEmpty(tid)) url.append("&kind=").append(tid);

            JSONObject root = new JSONObject(get(url.toString()));
            JSONArray cards = root.optJSONArray("cards");
            if (cards != null) {
                for (int i = 0; i < cards.length(); i++) {
                    JSONObject card = cards.optJSONObject(i);
                    if (card != null) list.add(parseCard(card));
                }
            }
        } catch (Exception ignored) {}
        return Result.string(list);
    }

    @Override
    public String detailContent(List<String> ids) {
        ArrayList<Vod> empty = new ArrayList<>();
        if (ids == null || ids.isEmpty()) return Result.string(empty);

        String cardId = ids.get(0);
        try {
            // 1) 拉 dongpian detail API
            JSONObject d = new JSONObject(get(SITE + "/v1/catalog/" + cardId));

            Vod vod = new Vod();
            vod.setVodId(d.optString("id", cardId));
            vod.setVodName(d.optString("title"));
            vod.setVodPic(d.optString("poster_url"));
            vod.setVodContent(d.optString("description"));
            vod.setTypeName(d.optString("content_kind", ""));
            vod.setVodYear(d.optInt("year") > 0 ? String.valueOf(d.optInt("year")) : "");
            vod.setVodArea(d.optString("area"));
            vod.setVodRemarks(d.optString("remarks"));
            vod.setVodActor(joinJsonArray(d.optJSONArray("actors"), " / "));
            vod.setVodDirector(joinJsonArray(d.optJSONArray("directors"), " / "));

            // 2) 拿第一集 token
            JSONArray dpEps = d.optJSONArray("episodes");
            if (dpEps == null || dpEps.length() == 0) return Result.string(vod);
            String firstToken = dpEps.getJSONObject(0).optString("token");
            if (TextUtils.isEmpty(firstToken)) return Result.string(vod);

            // 3) 并行 bootstrap：resolve 第一集 + 拉全集 tokens
            String firstResolveRaw = null;
            String epListRaw = null;
            ExecutorService bootstrapPool = Executors.newFixedThreadPool(2);
            try {
                Future<String> fResolve = bootstrapPool.submit(new Callable<String>() {
                    @Override
                    public String call() {
                        try { return get(SITE + "/v1/playback/resolve/" + firstToken); }
                        catch (Exception e) { return null; }
                    }
                });
                Future<String> fEpList = bootstrapPool.submit(new Callable<String>() {
                    @Override
                    public String call() {
                        try { return get(SITE + "/v1/playback/episodes/" + firstToken); }
                        catch (Exception e) { return null; }
                    }
                });
                firstResolveRaw = fResolve.get(REQUEST_TIMEOUT_SEC, TimeUnit.SECONDS);
                epListRaw = fEpList.get(REQUEST_TIMEOUT_SEC, TimeUnit.SECONDS);
            } finally {
                bootstrapPool.shutdown();
            }

            if (TextUtils.isEmpty(firstResolveRaw)) return Result.string(vod);
            JSONObject firstResolve = new JSONObject(firstResolveRaw);

            // 4) 选出所有线路（官方 + 普通，按 provider 去重）
            JSONArray firstLineOpts = firstResolve.optJSONArray("line_options");
            ArrayList<Provider> allProviders = pickAllProviders(firstLineOpts);
            if (allProviders.isEmpty()) return Result.string(vod);
            boolean hasOfficial = false;
            for (Provider p : allProviders) if (p.needsResolveLine) { hasOfficial = true; break; }

            // 5) 收集全集 tokens + titles
            ArrayList<String> allTokens = new ArrayList<>();
            ArrayList<String> allTitles = new ArrayList<>();

            allTokens.add(firstToken);
            JSONObject curEp = firstResolve.optJSONObject("current_episode");
            String firstName = curEp == null ? null : curEp.optString("display_name");
            if (TextUtils.isEmpty(firstName)) firstName = curEp == null ? null : curEp.optString("title");
            if (TextUtils.isEmpty(firstName)) firstName = "第1集";
            allTitles.add(firstName);

            if (!TextUtils.isEmpty(epListRaw)) {
                JSONObject epList = new JSONObject(epListRaw);
                JSONArray eps = epList.optJSONArray("episodes");
                if (eps != null && eps.length() > 1) {
                    for (int i = 1; i < eps.length(); i++) {
                        JSONObject ep = eps.getJSONObject(i);
                        allTokens.add(ep.optString("token"));
                        String name = ep.optString("display_name");
                        if (TextUtils.isEmpty(name)) name = ep.optString("title");
                        if (TextUtils.isEmpty(name)) name = "第" + (i + 1) + "集";
                        allTitles.add(name);
                    }
                }
            }
            if (allTokens.size() < dpEps.length()) {
                for (int i = allTokens.size(); i < dpEps.length(); i++) {
                    JSONObject ep = dpEps.getJSONObject(i);
                    allTokens.add(ep.optString("token"));
                    String name = ep.optString("title");
                    if (TextUtils.isEmpty(name)) name = "第" + (i + 1) + "集";
                    allTitles.add(name);
                }
            }

            // 6) 初始化 providerUrls 并填第一集 direct 线路
            int totalEps = allTokens.size();
            Map<String, ArrayList<String>> providerUrls = new LinkedHashMap<>();
            for (Provider p : allProviders) {
                ArrayList<String> urls = new ArrayList<>(totalEps);
                for (int i = 0; i < totalEps; i++) urls.add("");
                providerUrls.put(p.id, urls);
            }
            fillDirectUrls(providerUrls, allProviders, firstLineOpts, 0);

            // 7) 并发全集 resolve
            if (totalEps > 1 || hasOfficial) {
                ExecutorService resolvePool = Executors.newFixedThreadPool(RESOLVE_THREADS);

                // 7a) GET /v1/playback/resolve/{ep_token} 全集
                ArrayList<Future<String[]>> futures = new ArrayList<>();
                for (int i = 1; i < totalEps; i++) {
                    final String token = allTokens.get(i);
                    final int epIdx = i;
                    futures.add(resolvePool.submit(new Callable<String[]>() {
                        @Override
                        public String[] call() {
                            try {
                                return new String[]{String.valueOf(epIdx), get(SITE + "/v1/playback/resolve/" + token)};
                            } catch (Exception e) {
                                return new String[]{String.valueOf(epIdx), null};
                            }
                        }
                    }));
                }

                ArrayList<String[]> allResolveResults = new ArrayList<>();
                allResolveResults.add(new String[]{"0", firstResolveRaw});

                long deadline = System.currentTimeMillis() + RESOLVE_TOTAL_TIMEOUT_SEC * 1000L;
                for (Future<String[]> fut : futures) {
                    long remaining = deadline - System.currentTimeMillis();
                    if (remaining <= 0) break;
                    try {
                        String[] pair = fut.get(Math.max(remaining, 1000), TimeUnit.MILLISECONDS);
                        allResolveResults.add(pair);
                        int epIdx = Integer.parseInt(pair[0]);
                        if (pair[1] != null) {
                            JSONObject r = new JSONObject(pair[1]);
                            fillDirectUrls(providerUrls, allProviders, r.optJSONArray("line_options"), epIdx);
                        }
                    } catch (Exception ignored) {}
                }

                // 7b) POST /v1/playback/resolve-line 解析官方线路
                if (hasOfficial) {
                    ArrayList<Object[]> officialJobs = new ArrayList<>();
                    Map<String, Provider> pidMap = new HashMap<>();
                    for (Provider p : allProviders) pidMap.put(p.id, p);

                    for (String[] pair : allResolveResults) {
                        int epIdx = Integer.parseInt(pair[0]);
                        if (pair[1] == null) continue;
                        JSONObject r;
                        try { r = new JSONObject(pair[1]); } catch (Exception e) { continue; }
                        JSONArray lo = r.optJSONArray("line_options");
                        if (lo == null) continue;
                        for (int i = 0; i < lo.length(); i++) {
                            JSONObject line = lo.optJSONObject(i);
                            if (line == null) continue;
                            if (!line.optBoolean("resolve_required", true)) continue;
                            if (!"resolve_ticket".equals(line.optString("url_kind", ""))) continue;
                            String pid = line.optString("provider_id");
                            Provider p = pidMap.get(pid);
                            if (p == null || !p.needsResolveLine) continue;
                            String url = line.optString("url", "");
                            String ticket = url.startsWith("resolve://") ? url.substring("resolve://".length()) : "";
                            if (TextUtils.isEmpty(ticket)) continue;
                            officialJobs.add(new Object[]{epIdx, pid, ticket});
                        }
                    }

                    if (!officialJobs.isEmpty()) {
                        ArrayList<Future<Object[]>> lineFutures = new ArrayList<>();
                        for (final Object[] job : officialJobs) {
                            lineFutures.add(resolvePool.submit(new Callable<Object[]>() {
                                @Override
                                public Object[] call() {
                                    int epIdx = (Integer) job[0];
                                    String pid = (String) job[1];
                                    String ticket = (String) job[2];
                                    try {
                                        JSONObject body = new JSONObject();
                                        body.put("ticket", ticket);
                                        String raw = post(SITE + "/v1/playback/resolve-line?view=compact", body.toString());
                                        JSONObject resp = new JSONObject(raw);
                                        JSONObject line = resp.optJSONObject("line");
                                        if (line != null) {
                                            String realUrl = line.optString("url", "");
                                            if (!TextUtils.isEmpty(realUrl)) {
                                                return new Object[]{epIdx, pid, realUrl};
                                            }
                                        }
                                    } catch (Exception ignored) {}
                                    return null;
                                }
                            }));
                        }

                        for (Future<Object[]> fut : lineFutures) {
                            try {
                                Object[] result = fut.get(REQUEST_TIMEOUT_SEC, TimeUnit.SECONDS);
                                if (result != null) {
                                    int epIdx = (Integer) result[0];
                                    String pid = (String) result[1];
                                    String realUrl = (String) result[2];
                                    ArrayList<String> slot = providerUrls.get(pid);
                                    if (slot != null && epIdx >= 0 && epIdx < slot.size()) {
                                        if (TextUtils.isEmpty(slot.get(epIdx))) {
                                            slot.set(epIdx, realUrl);
                                        }
                                    }
                                }
                            } catch (Exception ignored) {}
                        }
                    }
                }

                resolvePool.shutdown();
            }

            // 8) 组装 VodPlayFrom / VodPlayUrl
            ArrayList<String> fromList = new ArrayList<>();
            ArrayList<String> urlGroupList = new ArrayList<>();
            for (Provider p : allProviders) {
                ArrayList<String> urls = providerUrls.get(p.id);
                if (urls == null) continue;
                ArrayList<String> items = new ArrayList<>();
                for (int i = 0; i < allTitles.size(); i++) {
                    String url = i < urls.size() ? urls.get(i) : "";
                    if (!TextUtils.isEmpty(url)) {
                        items.add(allTitles.get(i) + "$" + url);
                    }
                }
                if (!items.isEmpty()) {
                    fromList.add(p.label);
                    urlGroupList.add(join("#", items));
                }
            }

            if (!urlGroupList.isEmpty()) {
                vod.setVodPlayFrom(join("$$$", fromList));
                vod.setVodPlayUrl(join("$$$", urlGroupList));
            }
            return Result.string(vod);

        } catch (Exception e) {
            return Result.string(empty);
        }
    }

    @Override
    public String searchContent(String key, boolean quick) {
        return searchContent(key, quick, "1");
    }

    /**
     * 原生搜索：GET /v1/browse/catalog?q=<keyword>&limit=50&page=N
     * 注意：search= 参数在当前后端已失效，只有 q= 生效。
     */
    @Override
    public String searchContent(String key, boolean quick, String pg) {
        ArrayList<Vod> list = new ArrayList<>();
        if (TextUtils.isEmpty(key)) return Result.string(list);
        if (TextUtils.isEmpty(pg)) pg = "1";

        try {
            // URL encode 关键字
            String encodedKey = java.net.URLEncoder.encode(key, StandardCharsets.UTF_8.name());
            int pageNum = Integer.parseInt(pg);
            // 后端单页最大 50，page 参数从 1 开始
            String url = SITE + "/v1/browse/catalog?q=" + encodedKey
                    + "&limit=" + SEARCH_PAGE_LIMIT
                    + "&page=" + pageNum;

            JSONObject root = new JSONObject(get(url));
            JSONArray cards = root.optJSONArray("cards");
            if (cards != null) {
                for (int i = 0; i < cards.length(); i++) {
                    JSONObject card = cards.optJSONObject(i);
                    if (card != null) list.add(parseCard(card));
                }
            }
            return Result.string(list);

        } catch (Exception e) {
            return Result.string(list);
        }
    }

    @Override
    public String playerContent(String flag, String id, List<String> vipFlags) {
        try {
            Map<String, String> headers = new HashMap<>();
            headers.put("User-Agent", "Mozilla/5.0 (Linux; Android 12) AppleWebKit/537.36 Chrome/120.0.0.0 Mobile Safari/537.36");
            headers.put("Accept", "*/*");
            return Result.get().url(id).header(headers).parse(0).string();
        } catch (Exception e) {
            return Result.get().url(id).parse(0).string();
        }
    }

    // ==================== Provider 选择 ====================

    /**
     * 从 line_options 选出所有线路（官方 + 普通，按 provider_id 去重）。
     * 先选官方线路（最多 MAX_OFFICIAL），再选普通线路（无上限直到 MAX_PROVIDERS）。
     */
    private ArrayList<Provider> pickAllProviders(JSONArray lineOptions) {
        ArrayList<Provider> result = new ArrayList<>();
        if (lineOptions == null) return result;
        Set<String> seen = new HashSet<>();
        int officialCount = 0;
        int directCount = 0;

        // 第一遍：官方线路
        for (int i = 0; i < lineOptions.length(); i++) {
            JSONObject line = lineOptions.optJSONObject(i);
            if (line == null) continue;
            boolean required = line.optBoolean("resolve_required", true);
            String urlKind = line.optString("url_kind", "");
            String url = line.optString("url", "");
            String pid = line.optString("provider_id");
            if (TextUtils.isEmpty(pid) || seen.contains(pid)) continue;

            if (required && "resolve_ticket".equals(urlKind) && url.startsWith("resolve://")) {
                if (officialCount >= MAX_OFFICIAL) continue;
                seen.add(pid);
                officialCount++;
                String label = line.optString("display_label");
                if (TextUtils.isEmpty(label)) label = line.optString("label");
                if (TextUtils.isEmpty(label)) label = pid;
                result.add(new Provider(pid, label, line.optString("play_from", ""), true));
            }
        }

        // 第二遍：普通直链（全部）
        for (int i = 0; i < lineOptions.length(); i++) {
            JSONObject line = lineOptions.optJSONObject(i);
            if (line == null) continue;
            boolean required = line.optBoolean("resolve_required", true);
            String urlKind = line.optString("url_kind", "");
            String url = line.optString("url", "");
            String pid = line.optString("provider_id");
            if (TextUtils.isEmpty(pid) || seen.contains(pid)) continue;
            if (directCount >= MAX_PROVIDERS) break;

            if (!required && "m3u8".equals(urlKind) && !TextUtils.isEmpty(url)) {
                seen.add(pid);
                directCount++;
                String label = line.optString("display_label");
                if (TextUtils.isEmpty(label)) label = line.optString("label");
                if (TextUtils.isEmpty(label)) label = pid;
                result.add(new Provider(pid, label, line.optString("play_from", ""), false));
            }
        }

        return result;
    }

    /** 根据一集的 line_options，填 direct 线路的 URL 到 providerUrls */
    private void fillDirectUrls(Map<String, ArrayList<String>> providerUrls,
                                 ArrayList<Provider> providers,
                                 JSONArray lineOptions,
                                 int epIdx) {
        if (lineOptions == null) return;
        Map<String, Provider> pidMap = new HashMap<>();
        for (Provider p : providers) pidMap.put(p.id, p);

        for (int i = 0; i < lineOptions.length(); i++) {
            JSONObject line = lineOptions.optJSONObject(i);
            if (line == null) continue;
            if (line.optBoolean("resolve_required", true)) continue;
            if (!"m3u8".equals(line.optString("url_kind", ""))) continue;

            String pid = line.optString("provider_id");
            Provider p = pidMap.get(pid);
            if (p == null || p.needsResolveLine) continue;
            String url = line.optString("url", "");
            if (TextUtils.isEmpty(url)) continue;

            ArrayList<String> slot = providerUrls.get(pid);
            if (slot != null && epIdx >= 0 && epIdx < slot.size()) {
                if (TextUtils.isEmpty(slot.get(epIdx))) {
                    slot.set(epIdx, url);
                }
            }
        }
    }

    /** Provider 内部数据类 */
    private static class Provider {
        final String id;
        final String label;
        final String playFrom;
        final boolean needsResolveLine;

        Provider(String id, String label, String playFrom, boolean needsResolveLine) {
            this.id = id;
            this.label = label;
            this.playFrom = playFrom;
            this.needsResolveLine = needsResolveLine;
        }
    }

    // ==================== 网络 + HMAC 签名 ====================

    private String get(String url) throws Exception {
        return request("GET", url, null);
    }

    private String post(String url, String jsonBody) throws Exception {
        return request("POST", url, jsonBody);
    }

    /**
     * HMAC-SHA256 签名请求。
     * payload 格式：METHOD \n pathWithQuery \n timestamp \n nonce
     */
    private String request(String method, String urlStr, String jsonBody) throws Exception {
        java.net.URL u = new java.net.URL(urlStr);
        String pathWithQuery = u.getPath();
        if (!TextUtils.isEmpty(u.getQuery())) pathWithQuery += "?" + u.getQuery();

        long ts = System.currentTimeMillis();
        String nonce = randomHex(16);
        String payload = method + "\n" + pathWithQuery + "\n" + ts + "\n" + nonce;
        String signature = hmacSha256Hex(SIGN_SECRET, payload);

        Request.Builder builder = new Request.Builder().url(urlStr);
        builder.header("User-Agent", "Mozilla/5.0 (Linux; Android 12) AppleWebKit/537.36 Chrome/120.0.0.0 Mobile Safari/537.36");
        builder.header("Accept", "application/json");
        builder.header("Referer", SITE + "/");
        for (Map.Entry<String, String> e : CLIENT_HEADERS.entrySet()) {
            builder.header(e.getKey(), e.getValue());
        }
        builder.header("x-ai-movie-timestamp", String.valueOf(ts));
        builder.header("x-ai-movie-nonce", nonce);
        builder.header("x-ai-movie-signature", signature);

        if ("POST".equals(method)) {
            RequestBody rb = RequestBody.create(
                    MediaType.parse("application/json; charset=utf-8"),
                    jsonBody == null ? "" : jsonBody);
            builder.post(rb);
        }

        try (Response resp = client.newCall(builder.build()).execute()) {
            if (!resp.isSuccessful() && resp.body() != null) {
                String body = resp.body().string();
                throw new Exception("HTTP " + resp.code() + " " + resp.message() + " body=" + body);
            }
            return resp.body() == null ? "" : resp.body().string();
        }
    }

    private static String hmacSha256Hex(String key, String data) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(key.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        byte[] raw = mac.doFinal(data.getBytes(StandardCharsets.UTF_8));
        StringBuilder sb = new StringBuilder();
        for (byte b : raw) sb.append(String.format("%02x", b));
        return sb.toString();
    }

    private String randomHex(int bytes) {
        byte[] buf = new byte[bytes];
        random.nextBytes(buf);
        StringBuilder sb = new StringBuilder();
        for (byte b : buf) sb.append(String.format("%02x", b));
        return sb.toString();
    }

    // ==================== 解析工具 ====================

    private Vod parseCard(JSONObject c) {
        String id = c.optString("id");
        String title = c.optString("title");
        String pic = c.optString("poster_url");
        String remarks = c.optString("remarks");
        Vod vod = new Vod(id, title, pic, remarks);

        String kind = c.optString("content_kind", "");
        if (!TextUtils.isEmpty(kind)) vod.setTypeName(kind);

        if (c.has("year")) vod.setVodYear(String.valueOf(c.optInt("year")));
        if (c.has("area")) vod.setVodArea(c.optString("area"));
        return vod;
    }

    private String joinJsonArray(JSONArray arr, String sep) {
        if (arr == null || arr.length() == 0) return "";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < arr.length(); i++) {
            if (i > 0) sb.append(sep);
            sb.append(arr.optString(i));
        }
        return sb.toString();
    }

    private String join(String sep, List<String> list) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < list.size(); i++) {
            if (i > 0) sb.append(sep);
            sb.append(list.get(i));
        }
        return sb.toString();
    }
}
