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
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import javax.crypto.Cipher;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;

import org.json.JSONArray;
import org.json.JSONObject;

/**
 * 云帧享 (baiyunvideo / 新云帧享)
 *
 * 2026-12 协议:
 * 1. /cache/zhaopian、/cache/videos、/cache/channel/首页 均为 AES-256 密文, 三条密钥逐条试解;
 *    解密用 GCM 的数据段(即 AES-CTR, IV = 前12字节 || 0x00000002), 不校验 tag.
 * 2. 分类/详情/首页全部走真实接口, 不再用搜索接口拼装.
 * 3. 播放必须先 POST /vc/api/device/isnew 注册设备拿 b / uid / newDeviceCode,
 *    vuk = md5(sid + "8" + VUK_KEY); 被拒时补跑广告回调并换设备重试.
 * 4. 站点的占位广告 https://hao.trgfd.cn/66.m3u8 必须过滤, 否则会误播广告.
 */
public class YunZhenXiang extends Spider {

    private static final String HOST = "https://js.trgfd.cn";
    private static final String PKG = "com.baiyunvideo.app";
    private static final String VER = "3.4.0";
    private static final String CHANNEL = "fenxiang";
    private static final String MODEL = "Redmi Note 12";
    private static final String BRAND = "云帧享";
    private static final String VUK_KEY = "uiju6talkolp98lll7VH7yuDxih7ujh";
    private static final String VUK_MIDDLE = "8";
    private static final String UA = "okhttp/4.12.0";

    private static final String[] DATA_KEYS = {
            "JPT5fjptd0qi1TZZxu53cA7XI2TvQkol",
            "qvn1u7FCfu8uao9oi80i8uVHVS8Dxih7",
            "8uiju6talkolp98lll7VH7yuDxih7ujh"
    };

    private static final String[] CLASSES = {"剧集", "电影", "综艺", "动漫", "少儿", "纪录片"};

    private static final String[][] FILTER_CLS = {
            {"剧集", "全部,爱情,古装,战争,喜剧,家庭,犯罪,武侠,冒险,动作,恐怖,悬疑,奇幻,剧情,历史,同性,短片,其他"},
            {"电影", "全部,喜剧,动作,科幻,爱情,家庭,悬疑,奇幻,剧情,恐怖,犯罪,动画,惊悚,战争,同性,冒险,灾难,其他"},
            {"综艺", "全部,真人秀,音乐,脱口秀"},
            {"动漫", "全部,爱情,武侠,喜剧,科幻,奇幻,家庭,热血,冒险,动作,剧情,同性,悬疑,惊悚,运动,历史,战争,动画"},
            {"少儿", "全部,看动画,玩玩具,听儿歌,看绘本,涨知识,学英语,识字拼音,好习惯,国学,做手工,冒险救援,生活日常,搞笑,动物,公主"},
            {"纪录片", "全部,自然,美食,社会,人文,历史,军事,科技,财经,探险,罪案,竞技,旅游"}
    };

    private static final String[][] FILTER_REGION = {
            {"剧集", "全部,大陆,香港,台湾,日本,韩国,美国,泰国,其他"},
            {"电影", "全部,大陆,香港,台湾,美国,日本,韩国,印度,泰国,英国,法国,其他"},
            {"综艺", "全部,大陆,香港,台湾,日本,韩国,美国,其他"},
            {"动漫", "全部,大陆,日本,美国,其他"},
            {"少儿", "全部,大陆,日本,美国,其他"},
            {"纪录片", "全部,大陆,海外"}
    };

    private static final String YEAR_LONG = "全部,2026,2025,2024,2023,2022,2021,2020,2019,2018,2017,2016,2015-2011,2010-2000,更早";

    private String textURL = HOST;
    private String ext = "";

    // 设备链
    private String dc = "";
    private String devB = "";
    private String ndev = "";
    private int uid = 0;
    private long devTime = 0;
    private boolean unlocked = false;

    private final Map<String, String> headers = new HashMap<>();

    private Map<String, String> baseHeaders() {
        Map<String, String> h = new HashMap<>();
        h.put("User-Agent", UA);
        h.put("Accept", "application/json, text/plain, */*");
        return h;
    }

    private String encode(String str) {
        try {
            return URLEncoder.encode(str == null ? "" : str, "UTF-8").replace("+", "%20");
        } catch (Exception e) {
            return str;
        }
    }

    private String fetch(String path) {
        try {
            String url = path.startsWith("http") ? path : textURL + path;
            String s = OkHttp.string(url, baseHeaders());
            return TextUtils.isEmpty(s) ? null : s;
        } catch (Exception e) {
            return null;
        }
    }

    private String postJson(String path, JSONObject body) {
        try {
            Map<String, String> h = baseHeaders();
            h.put("Content-Type", "application/json; charset=utf-8");
            String s = OkHttp.post(textURL + path, body.toString(), h).getBody();
            return TextUtils.isEmpty(s) ? null : s;
        } catch (Exception e) {
            return null;
        }
    }

    /** GCM 数据段 = AES-CTR, IV = nonce(12) || 0x00000002, 不校验 tag */
    private String ctr(String key, byte[] nonce, byte[] data) {
        try {
            byte[] iv = new byte[16];
            System.arraycopy(nonce, 0, iv, 0, Math.min(12, nonce.length));
            iv[15] = 2;
            Cipher c = Cipher.getInstance("AES/CTR/NoPadding");
            c.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key.getBytes("UTF-8"), "AES"), new IvParameterSpec(iv));
            return new String(c.doFinal(data), "UTF-8");
        } catch (Exception e) {
            return "";
        }
    }

    /** 明文 JSON 原样返回; 密文用密钥池逐条试解, 首字符是 { 或 [ 即命中 */
    private String decode(String raw) {
        if (TextUtils.isEmpty(raw)) return "";
        String text = raw.trim();
        if (text.startsWith("{") || text.startsWith("[")) return text;
        try {
            String b64 = text.replaceAll("[^A-Za-z0-9+/]", "");
            int pad = (4 - b64.length() % 4) % 4;
            for (int i = 0; i < pad; i++) b64 += "=";
            byte[] data = Base64.decode(b64, 0);
            if (data.length < 40) return "";
            byte[] nonce = new byte[12];
            System.arraycopy(data, 0, nonce, 0, 12);
            int end = data.length - 16;
            if (end <= 12) return "";
            byte[] body = new byte[end - 12];
            System.arraycopy(data, 12, body, 0, body.length);
            for (String key : DATA_KEYS) {
                String plain = ctr(key, nonce, body);
                String head = plain.trim();
                if (head.startsWith("{") || head.startsWith("[")) return head;
            }
        } catch (Exception ignored) {
        }
        return "";
    }

    private JSONArray parseArray(String raw) {
        try {
            String plain = decode(raw);
            return TextUtils.isEmpty(plain) ? new JSONArray() : new JSONArray(plain);
        } catch (Exception e) {
            return new JSONArray();
        }
    }

    private JSONObject parseObject(String raw) {
        try {
            String plain = decode(raw);
            return TextUtils.isEmpty(plain) ? null : new JSONObject(plain);
        } catch (Exception e) {
            return null;
        }
    }

    private String fixUrl(String url) {
        String s = url == null ? "" : url.trim();
        if (s.isEmpty()) return "";
        if (s.startsWith("//")) return "https:" + s;
        if (s.startsWith("/")) return textURL + s;
        if (s.startsWith("http://")) return "https://" + s.substring(7);
        return s;
    }

    private String clean(String v) {
        if (v == null || "null".equals(v)) return "";
        return v.replaceAll("<[^>]+>", "").replace("&nbsp;", " ").trim();
    }

    private JSONObject toVod(JSONObject item, String defType) {
        try {
            String id = clean(item.optString("videoId", item.optString("id")));
            String name = clean(item.optString("videoName", item.optString("name")));
            if (id.isEmpty() || name.isEmpty()) return null;
            JSONObject vod = new JSONObject();
            vod.put("vod_id", id);
            vod.put("vod_name", name);
            vod.put("vod_pic", fixUrl(item.optString("fengmiantu", item.optString("dahengtu"))));
            vod.put("vod_remarks", clean(item.optString("newchapter", item.optString("serialDesc", item.optString("remarks")))));
            vod.put("type_name", clean(item.optString("typeName", item.optString("class", defType))));
            vod.put("vod_year", item.optString("year", ""));
            vod.put("vod_area", item.optString("region", ""));
            vod.put("vod_actor", item.optString("actor", item.optString("yanyuan")));
            return vod;
        } catch (Exception e) {
            return null;
        }
    }

    private String listResult(JSONArray arr, int page, int pageSize, String defType) {
        try {
            JSONArray list = new JSONArray();
            for (int i = 0; i < arr.length(); i++) {
                JSONObject item = arr.optJSONObject(i);
                if (item == null) continue;
                JSONObject vod = toVod(item, defType);
                if (vod != null) list.put(vod);
            }
            JSONObject result = new JSONObject();
            result.put("page", page);
            result.put("pagecount", list.length() >= pageSize ? page + 1 : page);
            result.put("limit", pageSize);
            result.put("total", 9999);
            result.put("list", list);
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

    // ==================== 设备链 ====================

    private String deviceCode() {
        return md5("install|" + PKG + "|" + System.currentTimeMillis() + "|" + new Random().nextInt()).substring(0, 16);
    }

    private synchronized boolean register(boolean force) {
        if (!force && !TextUtils.isEmpty(devB) && System.currentTimeMillis() - devTime < 3600_000L) return true;
        if (TextUtils.isEmpty(dc) || force) dc = deviceCode();
        try {
            JSONObject body = new JSONObject();
            body.put("packageName", PKG);
            body.put("baoming", PKG);
            body.put("version", VER);
            body.put("channel", CHANNEL);
            body.put("uid", 0);
            body.put("modelName", MODEL);
            body.put("isOld000", 0);
            body.put("deviceCode", dc);
            body.put("newDeviceCode", "");
            JSONObject obj = parseObject(postJson("/vc/api/device/isnew", body));
            JSONObject data = obj == null ? null : obj.optJSONObject("data");
            if (data == null || TextUtils.isEmpty(data.optString("b"))) return false;
            devB = data.optString("b");
            uid = data.optInt("uid", 0);
            ndev = data.optString("newDeviceCode", "");
            devTime = System.currentTimeMillis();
            unlocked = false;
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    private JSONObject devBase() {
        JSONObject o = new JSONObject();
        try {
            o.put("baoming", PKG);
            o.put("packageName", PKG);
            o.put("version", VER);
            o.put("channel", CHANNEL);
            o.put("uid", uid);
            o.put("deviceCode", dc);
            o.put("newDeviceCode", ndev);
            o.put("b", devB);
            o.put("androidId", dc);
            o.put("modelName", MODEL);
        } catch (Exception ignored) {
        }
        return o;
    }

    /** 广告回调: 站点把设备判成老设备时补跑, 拿不到直链也不影响其它逻辑 */
    private void unlockAd() {
        if (TextUtils.isEmpty(devB)) return;
        try {
            postJson("/vc/api/getadjson", devBase());
            for (String act : new String[]{"show", "clicked", "closed"}) {
                JSONObject o = devBase();
                o.put("dongzhuo", act);
                postJson("/vc/api/addadian", o);
            }
            for (int s = 0; s <= 1; s++) {
                JSONObject o = new JSONObject();
                o.put("uid", uid);
                o.put("androidId", dc);
                o.put("newDeviceCode", ndev);
                o.put("b", devB);
                o.put("leixing", 1);
                o.put("baoming", PKG);
                o.put("channel", CHANNEL);
                o.put("version", VER);
                o.put("shiji", s);
                postJson("/vc/api/tongjiguanggao", o);
            }
            unlocked = true;
        } catch (Exception ignored) {
        }
    }

    // ==================== 播放 ====================

    private String vuk(String sid) {
        return md5(sid + VUK_MIDDLE + VUK_KEY);
    }

    private boolean badUrl(String u) {
        String s = u == null ? "" : u.trim();
        if (!s.matches("(?i)^https?://[A-Za-z0-9].*")) return true;
        // 站点拒播时给的占位广告
        return s.contains("66.m3u8");
    }

    private List<String> pickUrls(JSONObject obj) {
        List<String> out = new ArrayList<>();
        if (obj == null) return out;
        int code = obj.optInt("code", 0);
        if (code != 0) return out;
        JSONObject data = obj.optJSONObject("data");
        if (data == null) data = obj.optJSONObject("result");
        if (data == null) return out;
        JSONArray arr = data.optJSONArray("urlarr");
        if (arr != null) {
            for (int i = 0; i < arr.length(); i++) {
                String u = arr.optString(i, "");
                if (!badUrl(u) && !out.contains(u)) out.add(u);
            }
        } else {
            String s = data.optString("urlarr", "");
            if (!s.isEmpty()) {
                for (String u : s.split("[,\\s]+")) {
                    if (!badUrl(u) && !out.contains(u)) out.add(u);
                }
            }
        }
        for (String key : new String[]{"url", "m3u8", "playUrl"}) {
            String u = data.optString(key, "");
            if (!badUrl(u) && !out.contains(u)) out.add(u);
        }
        return out;
    }

    private String playOnce(String sid, String ji, int idx) {
        int[][] combos = {{0, 0, 1}, {2, 0, 1}, {0, 1, 1}};
        for (int[] c : combos) {
            String path = String.format("/vc/api/video/playurl?sid=%s&ji=%s&jiIndex=%d&t=%d&y=%d&isjiid=%d"
                            + "&androidId=%s&modelName=%s&newDeviceCode=%s&b=%s&version=%s&baoming=%s&channel=%s",
                    encode(sid), encode(ji), idx, c[0], c[1], c[2],
                    encode(dc), encode(MODEL), encode(ndev), encode(devB), encode(VER), encode(PKG), CHANNEL);
            Map<String, String> h = baseHeaders();
            h.put("vuk", vuk(sid));
            String resp;
            try {
                resp = OkHttp.string(textURL + path, h);
            } catch (Exception e) {
                continue;
            }
            List<String> urls = pickUrls(parseObject(resp));
            if (!urls.isEmpty()) return urls.get(0);
        }
        return "";
    }

    private String playUrl(String sid, String ji, int idx) {
        for (int attempt = 0; attempt < 2; attempt++) {
            if (attempt > 0) {
                // 设备被站点限制, 换一个设备号重登记
                register(true);
            } else if (!register(false)) {
                return "";
            }
            String url = playOnce(sid, ji, idx);
            if (!TextUtils.isEmpty(url)) return url;
            if (!unlocked) {
                unlockAd();
                url = playOnce(sid, ji, idx);
                if (!TextUtils.isEmpty(url)) return url;
            }
        }
        return "";
    }

    // ==================== 入口 ====================

    @Override
    public void init(Context context, String extend) {
        try { super.init(context, extend); } catch (Exception ignored) {}
        this.ext = extend;
        try {
            if (!TextUtils.isEmpty(extend) && extend.trim().startsWith("{")) {
                JSONObject obj = new JSONObject(extend);
                if (obj.has("host")) textURL = obj.optString("host", HOST);
            }
        } catch (Exception ignored) {
        }
        headers.put("User-Agent", UA);
    }

    private JSONArray options(String csv) {
        JSONArray arr = new JSONArray();
        for (String s : csv.split(",")) {
            if (s.isEmpty()) continue;
            try {
                JSONObject o = new JSONObject();
                o.put("n", s);
                o.put("v", s);
                arr.put(o);
            } catch (Exception ignored) {
            }
        }
        return arr;
    }

    private String csvOf(String[][] table, String type) {
        for (String[] row : table) if (row[0].equals(type)) return row[1];
        return "全部";
    }

    @Override
    public String homeContent(boolean filter) {
        try {
            JSONObject result = new JSONObject();
            JSONArray classes = new JSONArray();
            JSONObject filters = new JSONObject();
            for (String type : CLASSES) {
                JSONObject cls = new JSONObject();
                cls.put("type_name", type);
                cls.put("type_id", type);
                classes.put(cls);

                JSONArray group = new JSONArray();
                JSONObject c1 = new JSONObject();
                c1.put("key", "cls");
                c1.put("name", "类型");
                c1.put("value", options(csvOf(FILTER_CLS, type)));
                group.put(c1);
                JSONObject c2 = new JSONObject();
                c2.put("key", "region");
                c2.put("name", "地区");
                c2.put("value", options(csvOf(FILTER_REGION, type)));
                group.put(c2);
                JSONObject c3 = new JSONObject();
                c3.put("key", "year");
                c3.put("name", "年份");
                c3.put("value", options(YEAR_LONG));
                group.put(c3);
                JSONObject c4 = new JSONObject();
                c4.put("key", "sort");
                c4.put("name", "排序");
                c4.put("value", options("最新,最热,评分"));
                group.put(c4);
                filters.put(type, group);
            }
            result.put("class", classes);
            if (filter) result.put("filters", filters);
            return result.toString();
        } catch (Exception e) {
            return "{}";
        }
    }

    @Override
    public String homeVideoContent() {
        try {
            JSONArray blocks = parseArray(fetch("/cache/channel/" + encode("首页") + ".json"));
            JSONArray list = new JSONArray();
            for (int i = 0; i < blocks.length() && list.length() < 60; i++) {
                JSONObject b = blocks.optJSONObject(i);
                if (b == null) continue;
                String title = b.optString("title", b.optString("mokuaiming"));
                JSONArray arr = b.optJSONArray("data");
                if (arr == null) continue;
                String type = "";
                for (String c : CLASSES) if (title.contains(c)) type = c;
                for (int j = 0; j < arr.length() && list.length() < 60; j++) {
                    JSONObject item = arr.optJSONObject(j);
                    if (item == null) continue;
                    JSONObject vod = toVod(item, type);
                    if (vod != null) list.put(vod);
                }
            }
            if (list.length() == 0) {
                // 首页缓存不可用时退回搜索
                JSONArray arr = parseArray(fetch("/vc/api/search/" + encode("电影") + "/1.json"));
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject vod = toVod(arr.optJSONObject(i), "电影");
                    if (vod != null) list.put(vod);
                }
            }
            JSONObject result = new JSONObject();
            result.put("list", list);
            return result.toString();
        } catch (Exception e) {
            return "{}";
        }
    }

    @Override
    public String categoryContent(String tid, String pg, boolean filter, HashMap<String, String> extend) {
        int page;
        try { page = Integer.parseInt(pg); } catch (Exception e) { page = 1; }
        String type = tid == null ? "" : tid;
        boolean known = false;
        for (String c : CLASSES) if (c.equals(type)) known = true;
        if (!known) type = "剧集";

        String cls = "全部", region = "全部", year = "全部", sort = "最新";
        if (extend != null) {
            if (extend.containsKey("cls")) cls = extend.get("cls");
            if (extend.containsKey("region")) region = extend.get("region");
            if (extend.containsKey("year")) year = extend.get("year");
            if (extend.containsKey("sort")) sort = extend.get("sort");
        }
        if (sort == null || (!sort.equals("最热") && !sort.equals("评分"))) sort = "最新";
        String path;
        if ("少儿".equals(type)) {
            path = String.format("/cache/zhaopian/%s/%s/%s/%s/全部/全部/%s/%d.json",
                    encode(type), encode(cls), encode(region), encode(year), encode(sort), page);
        } else {
            path = String.format("/cache/zhaopian/%s/%s/%s/%s/%s/%d.json",
                    encode(type), encode(cls), encode(region), encode(year), encode(sort), page);
        }
        JSONArray arr = parseArray(fetch(path));
        return listResult(arr, page, 21, type);
    }

    @Override
    public String searchContent(String key, boolean quick) {
        return searchContent(key, quick, "1");
    }

    @Override
    public String searchContent(String key, boolean quick, String pg) {
        int page;
        try { page = Integer.parseInt(pg); } catch (Exception e) { page = 1; }
        JSONArray arr = parseArray(fetch(String.format("/vc/api/search/%s/%d.json", encode(key), page)));
        return listResult(arr, page, 18, "");
    }

    @Override
    public String detailContent(List<String> ids) {
        if (ids == null || ids.isEmpty()) return Result.string(new ArrayList<>());
        String vid = ids.get(0).replaceAll("\\D", "");
        if (vid.isEmpty()) return Result.string(new ArrayList<>());
        String path = String.format("/cache/videos/%d/%s.json?version=%s&baoming=%s&channel=%s",
                Integer.parseInt(vid) / 1000, vid, encode(VER), encode(PKG), CHANNEL);
        JSONObject detail = parseObject(fetch(path));
        if (detail == null) return Result.string(new ArrayList<>());

        try {
            JSONObject vod = new JSONObject();
            String name = clean(detail.optString("videoName", detail.optString("name")));
            vod.put("vod_id", vid);
            vod.put("vod_name", name);
            vod.put("vod_pic", fixUrl(detail.optString("fengmiantu", detail.optString("dahengtu"))));
            vod.put("type_name", clean(detail.optString("class", detail.optString("typeName"))));
            vod.put("vod_year", detail.optString("year", ""));
            vod.put("vod_area", detail.optString("region", ""));
            vod.put("vod_actor", clean(detail.optString("actor")));
            vod.put("vod_content", clean(detail.optString("blurb", detail.optString("shortBlurb"))));
            vod.put("vod_remarks", clean(detail.optString("remarks")));
            vod.put("vod_play_from", BRAND);

            JSONArray play = detail.optJSONArray("playUrlList");
            ArrayList<String> eps = new ArrayList<>();
            if (play != null) {
                for (int i = 0; i < play.length(); i++) {
                    JSONObject ep = play.optJSONObject(i);
                    if (ep == null) continue;
                    String nm = clean(ep.optString("name"));
                    if (nm.isEmpty()) nm = String.valueOf(i + 1);
                    if (nm.matches("\\d+")) nm = "第" + nm + "集";
                    eps.add(String.format("%s$%s|%d|%s", nm, vid, i, ep.optString("ji", "")));
                }
            }
            vod.put("vod_play_url", TextUtils.join("#", eps));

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
    public String playerContent(String flag, String id, List<String> vipFlags) {
        Map<String, String> header = new HashMap<>();
        header.put("User-Agent", UA);
        try {
            Matcher m = Pattern.compile("^(\\d+)\\|(\\d+)\\|(\\d*)$").matcher(id == null ? "" : id.trim());
            if (!m.find()) return Result.get().url("").parse(0).header(header).string();
            String url = playUrl(m.group(1), m.group(3), Integer.parseInt(m.group(2)));
            return Result.get().url(url).parse(0).header(header).string();
        } catch (Exception e) {
            return Result.get().url("").parse(0).header(header).string();
        }
    }
}
