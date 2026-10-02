package com.github.catvod.spider;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.text.TextUtils;
import android.util.Log;

import com.github.catvod.bean.Class;
import com.github.catvod.bean.Result;
import com.github.catvod.bean.Vod;
import com.github.catvod.crawler.Spider;
import com.github.catvod.net.OkHttp;
import com.googlecode.tesseract.android.TessBaseAPI;

import org.json.JSONObject;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.select.Elements;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.lang.reflect.Field;
import java.io.IOException;

import okhttp3.FormBody;
import okhttp3.Request;
import okhttp3.Response;

public class FengYe extends Spider {

    private static final String TAG = "FengYe";
    private String siteUrl = "https://maihaolian.com";
    private Context mContext;

    // ========== 静态Cookie，跨请求共享 ==========
    private static String sessionCookie = "";
    private static boolean libsLoaded = false;
    private static boolean tessdataExtracted = false;

    private static final String UA = "Mozilla/5.0 (Linux; Android 14; SM-S918B) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/137.0.0.0 Mobile Safari/537.36";

    private static final Pattern PATTERN_DETAIL_ID = Pattern.compile("/detail/(\\d+)\\.html");
    private static final Pattern PATTERN_PLAY_ID = Pattern.compile("/play/(.*?)\\.html");
    private static final Pattern PATTERN_PAGE_TYPE = Pattern.compile("-(\\d+)\\.html");
    private static final Pattern PATTERN_PAGE_LABEL = Pattern.compile("/page/(\\d+)\\.html");
    private static final Pattern PATTERN_PLAYER_AAAA = Pattern.compile("player_aaaa=(\\{.*?\\})</script>", Pattern.DOTALL);
    private static final Pattern PATTERN_SEARCH_COUNT = Pattern.compile("const MY_CONSTANT\\s*=\\s*(\\d+)");

    // ========== 工具方法 ==========
    private String fixPic(String pic) {
        if (TextUtils.isEmpty(pic)) return "";
        if (pic.startsWith("//")) return "https:" + pic;
        if (!pic.contains("://")) return siteUrl + pic;
        return pic;
    }

    private Map<String, String> getHeaders(String referer) {
        Map<String, String> h = new HashMap<>();
        h.put("User-Agent", UA);
        h.put("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8");
        h.put("Accept-Language", "zh-CN,zh;q=0.9");
        
        String cookie = sessionCookie;
        if (TextUtils.isEmpty(cookie)) {
            cookie = "site_entry=1";
        } else if (!cookie.contains("site_entry=")) {
            cookie = cookie + "; site_entry=1";
        }
        h.put("Cookie", cookie);
        h.put("Referer", TextUtils.isEmpty(referer) ? siteUrl + "/" : referer);
        return h;
    }

    private Map<String, String> getVerifyHeaders(String referer) {
        Map<String, String> h = getHeaders(referer);
        h.put("Accept", "application/json, text/javascript, */*; q=0.01");
        h.put("X-Requested-With", "XMLHttpRequest");
        h.put("Origin", siteUrl);
        return h;
    }

    private okhttp3.Headers mapToHeaders(Map<String, String> map) {
        okhttp3.Headers.Builder builder = new okhttp3.Headers.Builder();
        for (Map.Entry<String, String> entry : map.entrySet()) {
            builder.add(entry.getKey(), entry.getValue());
        }
        return builder.build();
    }

    // ========== Cookie管理 ==========
    private void updateCookie(String setCookie) {
        if (TextUtils.isEmpty(setCookie)) return;
        String[] parts = setCookie.split(",");
        for (String part : parts) {
            String[] kv = part.trim().split(";");
            if (kv.length > 0) {
                String[] nv = kv[0].trim().split("=", 2);
                if (nv.length == 2) {
                    sessionCookie = mergeCookie(sessionCookie, nv[0].trim(), nv[1].trim());
                }
            }
        }
    }

    private String mergeCookie(String old, String name, String value) {
        if (TextUtils.isEmpty(old)) return name + "=" + value;
        StringBuilder sb = new StringBuilder();
        boolean replaced = false;
        for (String c : old.split(";")) {
            c = c.trim();
            if (c.isEmpty()) continue;
            String[] nv = c.split("=", 2);
            if (nv.length == 2 && nv[0].trim().equals(name)) {
                sb.append(name).append("=").append(value).append("; ");
                replaced = true;
            } else {
                sb.append(c).append("; ");
            }
        }
        if (!replaced) sb.append(name).append("=").append(value).append("; ");
        String r = sb.toString();
        return r.endsWith("; ") ? r.substring(0, r.length() - 2) : r;
    }

    private void extractCookies(Response response) {
        if (response == null) return;
        for (String c : response.headers("Set-Cookie")) {
            updateCookie(c);
        }
    }

    // ========== 网络请求 ==========
    private String fetch(String url) {
        return fetch(url, siteUrl + "/");
    }

    private String fetch(String url, String referer) {
        try {
            if (!url.startsWith("http")) url = siteUrl + (url.startsWith("/") ? url : "/" + url);
            Request request = new Request.Builder()
                    .url(url)
                    .headers(mapToHeaders(getHeaders(referer)))
                    .build();
            Response response = OkHttp.newCall(request);
            extractCookies(response);
            return response.body() != null ? response.body().string() : "";
        } catch (Exception e) {
            return "";
        }
    }

    private byte[] fetchBytes(String url) {
        return fetchBytes(url, siteUrl + "/");
    }

    private byte[] fetchBytes(String url, String referer) {
        try {
            if (!url.startsWith("http")) url = siteUrl + (url.startsWith("/") ? url : "/" + url);
            Map<String, String> h = getHeaders(referer);
            h.put("Accept", "image/avif,image/webp,image/apng,image/svg+xml,image/*,*/*;q=0.8");
            Request request = new Request.Builder()
                    .url(url)
                    .headers(mapToHeaders(h))
                    .build();
            Response response = OkHttp.newCall(request);
            extractCookies(response);
            return (response.isSuccessful() && response.body() != null) ? response.body().bytes() : null;
        } catch (Exception e) {
            return null;
        }
    }

    // ========== 核心：从 jar 内提取 tessdata + 加载 native so ==========

    @Override
    public void init(Context context, String extend) throws Exception {
        this.mContext = context;
        // 先加载 native libs（tess-two 依赖 libtess.so, liblept.so 等）
        loadNativeLibs();
        // 再提取 tessdata 训练数据
        extractTessData();
        sessionCookie = mergeCookie(sessionCookie, "site_entry", "1");
        fetch("/");
    }

    /**
     * 找到当前 spider jar 的真实文件路径
     * 通过反射 ClassLoader 拿到 DexPathList.dexElements
     */
    private File findSpiderJar() {
        try {
            ClassLoader cl = getClass().getClassLoader();
            // 遍历 parent chain
            ClassLoader current = cl;
            while (current != null) {
                try {
                    Field pathListField = current.getClass().getDeclaredField("pathList");
                    pathListField.setAccessible(true);
                    Object pathList = pathListField.get(current);
                    if (pathList == null) { current = current.getParent(); continue; }
                    Field dexElementsField = pathList.getClass().getDeclaredField("dexElements");
                    dexElementsField.setAccessible(true);
                    Object[] dexElements = (Object[]) dexElementsField.get(pathList);
                    for (Object element : dexElements) {
                        try {
                            Field pathField = element.getClass().getDeclaredField("path");
                            pathField.setAccessible(true);
                            String path = (String) pathField.get(element);
                            if (path != null && path.endsWith(".jar")) {
                                File jar = new File(path);
                                if (jar.exists()) {
                                    Log.d(TAG, "Found spider jar via ClassLoader: " + path);
                                    return jar;
                                }
                            }
                        } catch (NoSuchFieldException ignored) {}
                    }
                } catch (NoSuchFieldException ignored) {}
                current = current.getParent();
            }
        } catch (Exception e) {
            Log.e(TAG, "findSpiderJar via reflection failed: " + e.getMessage());
        }

        // 备选：在常见路径里扫描
        try {
            String[] searchDirs = {
                    mContext.getFilesDir().getAbsolutePath(),
                    mContext.getCacheDir().getAbsolutePath(),
                    "/data/data/" + mContext.getPackageName() + "/files",
                    "/data/data/" + mContext.getPackageName() + "/cache",
            };
            for (String dir : searchDirs) {
                File d = new File(dir);
                if (!d.exists() || !d.isDirectory()) continue;
                File[] files = d.listFiles();
                if (files == null) continue;
                for (File f : files) {
                    if (f.isFile() && f.getName().endsWith(".jar")) {
                        // 验证是不是我们的 jar（包含 assets/tessdata/eng.traineddata）
                        try {
                            ZipFile zf = new ZipFile(f);
                            if (zf.getEntry("assets/tessdata/eng.traineddata") != null) {
                                zf.close();
                                Log.d(TAG, "Found spider jar via scan: " + f.getAbsolutePath());
                                return f;
                            }
                            zf.close();
                        } catch (Exception ignored) {}
                    }
                }
            }
        } catch (Exception e) {
            Log.e(TAG, "findSpiderJar via scan failed: " + e.getMessage());
        }

        Log.e(TAG, "findSpiderJar: not found!");
        return null;
    }

    /**
     * 从 spider jar 里提取指定 zip entry 到目标文件
     */
    private boolean extractEntryFromJar(File jarFile, String entryName, File targetFile) {
        ZipFile zf = null;
        try {
            zf = new ZipFile(jarFile);
            ZipEntry entry = zf.getEntry(entryName);
            if (entry == null) return false;

            File parent = targetFile.getParentFile();
            if (parent != null && !parent.exists()) parent.mkdirs();

            InputStream is = zf.getInputStream(entry);
            FileOutputStream fos = new FileOutputStream(targetFile);
            byte[] buf = new byte[8192];
            int len;
            long total = 0;
            while ((len = is.read(buf)) != -1) {
                fos.write(buf, 0, len);
                total += len;
            }
            fos.close();
            is.close();

            if (targetFile.length() < 1024 * 1024) {
                Log.w(TAG, "Extracted file too small (" + targetFile.length() + "B), deleting");
                targetFile.delete();
                return false;
            }

            Log.d(TAG, "Extracted " + entryName + " -> " + targetFile.getAbsolutePath() + " (" + total + "B)");
            return true;
        } catch (Exception e) {
            Log.e(TAG, "extractEntryFromJar failed for " + entryName + ": " + e.getMessage());
            if (targetFile != null && targetFile.exists()) targetFile.delete();
            return false;
        } finally {
            if (zf != null) {
                try { zf.close(); } catch (IOException ignored) {}
            }
        }
    }

    /**
     * 从 custom_spider.jar 中提取 eng.traineddata 到 filesDir/tessdata/eng.traineddata
     * 优先级：ClassLoader ZipFile > 备选 ZipFile > Context.getAssets > getResourceAsStream
     */
    private void extractTessData() {
        if (tessdataExtracted) return;
        File targetFile = null;
        try {
            File tessDir = new File(mContext.getFilesDir(), "tessdata");
            if (!tessDir.exists()) tessDir.mkdirs();
            targetFile = new File(tessDir, "eng.traineddata");

            // 已存在且大小正常（eng.traineddata 约 3~4MB）就跳过
            if (targetFile.exists() && targetFile.length() > 1024 * 1024) {
                Log.d(TAG, "tessdata already exists: " + targetFile.getAbsolutePath() + " (" + targetFile.length() + "B)");
                tessdataExtracted = true;
                return;
            }

            // 方式1（最可靠）：从 custom_spider.jar 内部 ZipFile 提取
            File jarFile = findSpiderJar();
            if (jarFile != null) {
                // 试 assets/tessdata/eng.traineddata
                if (extractEntryFromJar(jarFile, "assets/tessdata/eng.traineddata", targetFile)) {
                    tessdataExtracted = true;
                    return;
                }
                // 试 tessdata/eng.traineddata（如果有被放在根目录）
                if (extractEntryFromJar(jarFile, "tessdata/eng.traineddata", targetFile)) {
                    tessdataExtracted = true;
                    return;
                }
            }

            // 方式2：Context.getAssets（极少数情况下 TVBox 把 spider assets 合并了）
            try {
                InputStream is = mContext.getAssets().open("tessdata/eng.traineddata");
                FileOutputStream fos = new FileOutputStream(targetFile);
                byte[] buf = new byte[8192];
                int len;
                while ((len = is.read(buf)) != -1) fos.write(buf, 0, len);
                fos.close();
                is.close();
                Log.d(TAG, "tessdata extracted via Context.getAssets");
                tessdataExtracted = true;
                return;
            } catch (Exception e) {
                Log.d(TAG, "Context.getAssets tessdata not found: " + e.getMessage());
            }

            // 方式3：classpath（极少数情况下资源在 classpath）
            try {
                InputStream is = getClass().getClassLoader().getResourceAsStream("assets/tessdata/eng.traineddata");
                if (is == null) is = getClass().getClassLoader().getResourceAsStream("tessdata/eng.traineddata");
                if (is != null) {
                    FileOutputStream fos = new FileOutputStream(targetFile);
                    byte[] buf = new byte[8192];
                    int len;
                    while ((len = is.read(buf)) != -1) fos.write(buf, 0, len);
                    fos.close();
                    is.close();
                    Log.d(TAG, "tessdata extracted via classpath");
                    tessdataExtracted = true;
                    return;
                }
            } catch (Exception e) {
                Log.d(TAG, "classpath tessdata not found: " + e.getMessage());
            }

            Log.e(TAG, "eng.traineddata NOT FOUND in any location! TessBaseAPI will fail.");
        } catch (Exception e) {
            Log.e(TAG, "extractTessData exception: " + e.getMessage());
            e.printStackTrace();
            if (targetFile != null && targetFile.exists()) targetFile.delete();
        }
    }

    /**
     * 加载 tess-two 需要的 native so 库
     * 优先用 System.loadLibrary（如果 TVBox 已经把 lib/ 目录正确处理）
     * 找不到则从 custom_spider.jar 里提取 so 到 filesDir/native/ 再手动 System.load
     */
    private void loadNativeLibs() {
        if (libsLoaded) return;
        String[] neededLibs = {"tess", "lept", "pngt", "jpgt"};

        // 方式1：直接 System.loadLibrary
        // 如果 apktool 打包时 lib/arm64-v8a/*.so 被正确处理进 APK，TVBox 的 Context 会自动 load
        try {
            for (String lib : neededLibs) {
                System.loadLibrary(lib);
            }
            Log.d(TAG, "Native libs loaded via System.loadLibrary");
            libsLoaded = true;
            return;
        } catch (UnsatisfiedLinkError e) {
            Log.d(TAG, "System.loadLibrary failed, will try extract from jar: " + e.getMessage());
        }

        // 方式2：从 jar 里提取 so 文件再手动 load
        try {
            File nativeDir = new File(mContext.getFilesDir(), "native_libs");
            if (!nativeDir.exists()) nativeDir.mkdirs();

            // 清理旧文件
            File[] oldFiles = nativeDir.listFiles();
            if (oldFiles != null) for (File f : oldFiles) f.delete();

            File jarFile = findSpiderJar();
            if (jarFile == null) {
                Log.e(TAG, "Cannot find spider jar to extract native libs!");
                return;
            }

            // 遍历 jar 里所有 .so 文件
            ZipFile zf = new ZipFile(jarFile);
            java.util.Enumeration<? extends ZipEntry> entries = zf.entries();
            while (entries.hasMoreElements()) {
                ZipEntry entry = entries.nextElement();
                String name = entry.getName();
                // 匹配 lib/arm64-v8a/*.so 或 lib/*.so
                if (name.contains(".so")) {
                    String soName = name.substring(name.lastIndexOf('/') + 1);
                    File target = new File(nativeDir, soName);
                    if (extractEntryFromJar(jarFile, name, target)) {
                        Log.d(TAG, "Extracted so: " + soName);
                    }
                }
            }
            zf.close();

            // 先 load 依赖顺序：jpgt, pngt, lept, tess
            String[] loadOrder = {"jpgt", "pngt", "lept", "tess"};
            for (String lib : loadOrder) {
                File soFile = new File(nativeDir, "lib" + lib + ".so");
                if (soFile.exists()) {
                    System.load(soFile.getAbsolutePath());
                    Log.d(TAG, "Loaded: " + soFile.getName());
                }
            }
            libsLoaded = true;
            Log.d(TAG, "Native libs loaded successfully from jar!");
        } catch (Exception e) {
            Log.e(TAG, "loadNativeLibs failed completely: " + e.getMessage());
            e.printStackTrace();
        }
    }

    // ========== 验证码处理 ==========
    private String resolveCaptcha(String inputUrl) {
        String html = fetch(inputUrl);
        if (!html.contains("系统安全验证") && !html.contains("captcha.php?type=code")) {
            return html;
        }

        Log.w(TAG, "Captcha detected for " + inputUrl + ", starting OCR resolve...");

        for (int i = 0; i < 5; i++) {
            try {
                String captchaUrl = siteUrl + "/captcha.php?type=code&r=" + System.currentTimeMillis();
                byte[] img = fetchBytes(captchaUrl, siteUrl + inputUrl);
                if (img == null || img.length == 0) {
                    Log.w(TAG, "captcha img fetch failed, retry " + i);
                    continue;
                }
                Log.d(TAG, "captcha img fetched, size=" + img.length);

                String code = ocr(img);
                Log.d(TAG, "ocr result attempt " + i + " => '" + code + "'");
                if (code.length() != 4) continue;

                FormBody body = new FormBody.Builder().add("check", code).build();
                Request post = new Request.Builder()
                        .url(siteUrl + "/captcha.php?type=verify")
                        .post(body)
                        .headers(mapToHeaders(getVerifyHeaders(siteUrl + inputUrl)))
                        .build();

                Response resp = OkHttp.newCall(post);
                extractCookies(resp);
                String result = resp.body() != null ? resp.body().string() : "";
                Log.d(TAG, "verify response attempt " + i + ": " + result);

                JSONObject json = new JSONObject(result);
                if (json.optInt("code") == 1) {
                    Log.d(TAG, "Captcha resolved! code=OK, cookie updated");
                    sessionCookie = mergeCookie(sessionCookie, "site_entry", "1");
                    Thread.sleep(600);
                    return fetch(inputUrl);
                }
                Thread.sleep(300);
            } catch (Exception e) {
                Log.e(TAG, "resolveCaptcha exception attempt " + i + ": " + e.getMessage());
                e.printStackTrace();
            }
        }
        Log.e(TAG, "Captcha FAILED after 5 attempts!");
        return "";
    }

    /**
     * OCR识别：针对枫叶影院2色验证码优化
     */
    private String ocr(byte[] imgBytes) {
        try {
            // 诊断日志：确认 tessdata 和 libs 状态
            File tessFile = new File(mContext.getFilesDir(), "tessdata/eng.traineddata");
            Log.d(TAG, "ocr start: tessdata exists=" + tessFile.exists()
                    + " size=" + (tessFile.exists() ? tessFile.length() : 0)
                    + " libsLoaded=" + libsLoaded
                    + " tessdataExtracted=" + tessdataExtracted);

            Bitmap bmp = BitmapFactory.decodeByteArray(imgBytes, 0, imgBytes.length);
            if (bmp == null) {
                Log.e(TAG, "ocr: decodeByteArray failed, bytes=" + imgBytes.length);
                return "";
            }

            int w = bmp.getWidth(), h = bmp.getHeight();
            int[] pixels = new int[w * h];
            bmp.getPixels(pixels, 0, w, 0, 0, w, h);

            int[] thresholds = new int[]{180, 150, 200};
            String best = "";

            for (int threshold : thresholds) {
                String textA = ocrWithThreshold(bmp, pixels, w, h, threshold, false);
                Log.d(TAG, "ocr threshold=" + threshold + " invert=false => '" + textA + "'");
                if (textA.length() == 4) return textA;

                String textB = ocrWithThreshold(bmp, pixels, w, h, threshold, true);
                Log.d(TAG, "ocr threshold=" + threshold + " invert=true  => '" + textB + "'");
                if (textB.length() == 4) return textB;

                if (textA.length() > best.length()) best = textA;
                if (textB.length() > best.length()) best = textB;
            }
            Log.d(TAG, "ocr best=' " + best + "'");
            return best;
        } catch (Exception e) {
            Log.e(TAG, "ocr failed: " + e.getMessage());
            e.printStackTrace();
            return "";
        }
    }

    private String ocrWithThreshold(Bitmap bmp, int[] pixels, int w, int h, int threshold, boolean invert) {
        Bitmap scaled = Bitmap.createBitmap(w * 3, h * 3, Bitmap.Config.ARGB_8888);

        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                int p = pixels[y * w + x];
                int gray = ((p >> 16) & 0xff) * 299 / 1000
                         + ((p >> 8) & 0xff) * 587 / 1000
                         + (p & 0xff) * 114 / 1000;

                int color;
                if (invert) {
                    color = gray < threshold ? Color.WHITE : Color.BLACK;
                } else {
                    color = gray < threshold ? Color.BLACK : Color.WHITE;
                }

                for (int dy = 0; dy < 3; dy++)
                    for (int dx = 0; dx < 3; dx++)
                        scaled.setPixel(x * 3 + dx, y * 3 + dy, color);
            }
        }

        TessBaseAPI tess = null;
        try {
            tess = new TessBaseAPI();
            boolean initOk = tess.init(mContext.getFilesDir().getAbsolutePath(), "eng");
            if (!initOk) {
                Log.e(TAG, "TessBaseAPI.init returned false! tessdata may be corrupted or missing.");
                return "";
            }
            tess.setVariable("tessedit_char_whitelist", "0123456789");
            tess.setPageSegMode(TessBaseAPI.PageSegMode.PSM_SINGLE_WORD);
            tess.setImage(scaled);
            String text = tess.getUTF8Text();
            return text != null ? text.replaceAll("[^0-9]", "").trim() : "";
        } catch (UnsatisfiedLinkError e) {
            Log.e(TAG, "UnsatisfiedLinkError in TessBaseAPI! Native libs not loaded: " + e.getMessage());
            return "";
        } catch (Exception e) {
            Log.e(TAG, "TessBaseAPI exception: " + e.getMessage());
            return "";
        } finally {
            if (tess != null) {
                try { tess.end(); } catch (Exception ignored) {}
            }
            scaled.recycle();
        }
    }

    // ========== 解析列表 ==========
    private ArrayList<Vod> parseList(String html) {
        ArrayList<Vod> list = new ArrayList<>();
        LinkedHashSet<String> idSet = new LinkedHashSet<>();
        Document doc = Jsoup.parse(html);
        for (Element item : doc.select("a.public-list-exp")) {
            Matcher m = PATTERN_DETAIL_ID.matcher(item.attr("href"));
            if (m.find() && idSet.add(m.group(1))) {
                String id = m.group(1);
                Element img = item.selectFirst("img");
                String name = img != null ? img.attr("alt") : "";
                if (TextUtils.isEmpty(name) && img != null) name = img.attr("title");
                String pic = img != null ? fixPic(img.attr("data-src")) : "";
                if (TextUtils.isEmpty(pic) && img != null) pic = fixPic(img.attr("src"));

                Element remarkEl = item.selectFirst(".public-list-prb, .ft2");
                String remark = remarkEl != null ? remarkEl.text() : "";

                Vod vod = new Vod(id, name, pic, remark);
                list.add(vod);
            }
        }
        return list;
    }

    // ========== 首页 ==========
    @Override
    public String homeContent(boolean filter) throws Exception {
        ArrayList<Class> classes = new ArrayList<>();
        classes.add(new Class("/label/qq.html", "腾讯VIP"));
        classes.add(new Class("/label/youku.html", "优酷VIP"));
        classes.add(new Class("/label/bli.html", "B站VIP"));
        classes.add(new Class("/label/duanju.html", "红果短剧"));
        classes.add(new Class("2", "电视剧"));
        classes.add(new Class("1", "电影"));
        classes.add(new Class("4", "动漫"));
        classes.add(new Class("3", "综艺"));
        classes.add(new Class("5", "短剧"));
        return Result.string(classes, new ArrayList<>());
    }

    @Override
    public String homeVideoContent() throws Exception {
        return Result.string(parseList(resolveCaptcha("/")));
    }

    // ========== 分类 ==========
    @Override
    public String categoryContent(String tid, String pg, boolean filter, HashMap<String, String> extend) throws Exception {
        String url;
        if (tid.startsWith("/label/")) {
            if ("1".equals(pg)) {
                url = tid;
            } else {
                url = tid.replace(".html", "") + "/page/" + pg + ".html";
            }
        } else {
            if ("1".equals(pg)) {
                url = "/type/" + tid + ".html";
            } else {
                url = "/type/" + tid + "-" + pg + ".html";
            }
        }

        String html = resolveCaptcha(url);
        ArrayList<Vod> list = parseList(html);

        int page = Integer.parseInt(pg);
        int totalPage = page;
        Document doc = Jsoup.parse(html);
        for (Element el : doc.select("a.page-link")) {
            if ("尾页".equals(el.text())) {
                String href = el.attr("href");
                Matcher mLabel = PATTERN_PAGE_LABEL.matcher(href);
                Matcher mType = PATTERN_PAGE_TYPE.matcher(href);
                if (mLabel.find()) {
                    totalPage = Integer.parseInt(mLabel.group(1));
                } else if (mType.find()) {
                    totalPage = Integer.parseInt(mType.group(1));
                }
            }
        }
        if (list.isEmpty()) totalPage = page;

        return Result.string(page, totalPage, 36, 9999, list);
    }

    // ========== 详情 ==========
    @Override
    public String detailContent(List<String> ids) throws Exception {
        String id = ids.get(0).split("#")[0].trim();
        String html = fetch("/detail/" + id + ".html");
        Document doc = Jsoup.parse(html);

        Vod vod = new Vod(id, "", "");
        Element title = doc.selectFirst("h3.slide-info-title");
        vod.setVodName(title != null ? title.text().trim() : "");

        Element img = doc.selectFirst("img.lazy");
        vod.setVodPic(img != null ? fixPic(img.attr("data-src")) : "");

        for (Element el : doc.select(".slide-info")) {
            String text = el.text().trim();
            if (text.startsWith("导演：")) vod.setVodDirector(text.replace("导演：", "").trim());
            if (text.startsWith("演员：")) vod.setVodActor(text.replace("演员：", "").trim());
        }

        Element desc = doc.selectFirst("#height_limit");
        vod.setVodContent(desc != null ? desc.text().trim() : "");

        ArrayList<String> sources = new ArrayList<>();
        for (Element tab : doc.select(".anthology-tab a.swiper-slide")) {
            String t = tab.text().trim();
            if (!TextUtils.isEmpty(t)) sources.add(t);
        }

        ArrayList<String> playUrls = new ArrayList<>();
        Elements boxes = doc.select(".anthology-list-box");
        for (int i = 0; i < boxes.size(); i++) {
            ArrayList<String> eps = new ArrayList<>();
            for (Element link : boxes.get(i).select("li a")) {
                Matcher m = PATTERN_PLAY_ID.matcher(link.attr("href"));
                if (m.find()) {
                    String name = link.text().trim();
                    if (TextUtils.isEmpty(name)) name = "正片";
                    eps.add(name + "$" + m.group(1));
                }
            }
            if (!eps.isEmpty() && i < sources.size()) {
                ArrayList<String> rev = new ArrayList<>();
                for (int j = eps.size() - 1; j >= 0; j--) rev.add(eps.get(j));
                playUrls.add(TextUtils.join("#", rev));
            }
        }

        ArrayList<String> valid = new ArrayList<>();
        for (int i = 0; i < sources.size(); i++) {
            if (i < playUrls.size()) valid.add(sources.get(i));
        }

        vod.setVodPlayFrom(TextUtils.join("$$$", valid));
        vod.setVodPlayUrl(TextUtils.join("$$$", playUrls));
        return Result.string(vod);
    }

    // ========== 播放 ==========
    @Override
    public String playerContent(String flag, String id, List<String> vipFlags) throws Exception {
        String vid = id.trim();
        if (vid.contains("$")) vid = vid.substring(vid.lastIndexOf("$") + 1);
        if (vid.contains("/")) vid = vid.substring(vid.lastIndexOf("/") + 1);

        String playUrl = vid.startsWith("http") ? vid : siteUrl + "/play/" + vid + ".html";
        String html = fetch(playUrl);
        if (TextUtils.isEmpty(html)) {
            return Result.get().url(playUrl).parse(1).header(getHeaders("")).string();
        }

        Matcher m = PATTERN_PLAYER_AAAA.matcher(html);
        if (!m.find()) {
            return Result.get().url(playUrl).parse(1).header(getHeaders("")).string();
        }

        try {
            JSONObject json = new JSONObject(m.group(1));
            String url = json.optString("url");
            if (!TextUtils.isEmpty(url) && url.startsWith("http") && (url.contains(".m3u8") || url.contains(".mp4"))) {
                return Result.get().url(url).parse(0).header(getHeaders("")).string();
            }
        } catch (Exception e) {}
        return Result.get().url(playUrl).parse(1).header(getHeaders("")).string();
    }

    // ========== 搜索 ==========
    @Override
    public String searchContent(String key, boolean quick, String pg) throws Exception {
        String keyword = key == null ? "" : key.trim();
        String url = "/cupfox-search/------------" + URLEncoder.encode(keyword, "UTF-8")
                   + "----------" + pg + "---.html";

        String html = resolveCaptcha(url);
        ArrayList<Vod> list = parseList(html);

        int page = Integer.parseInt(pg);
        int totalPage = page;
        Document doc = Jsoup.parse(html);
        for (Element el : doc.select("a.page-link")) {
            if ("尾页".equals(el.text())) {
                Matcher m = PATTERN_PAGE_TYPE.matcher(el.attr("href"));
                if (m.find()) totalPage = Integer.parseInt(m.group(1));
            }
        }
        if (list.isEmpty()) totalPage = page;

        int totalCount = list.size();
        Matcher countM = PATTERN_SEARCH_COUNT.matcher(html);
        if (countM.find()) totalCount = Integer.parseInt(countM.group(1));

        return Result.string(page, totalPage, 36, totalCount, list);
    }

    @Override
    public String searchContent(String key, boolean quick) throws Exception {
        return searchContent(key, quick, "1");
    }
}
