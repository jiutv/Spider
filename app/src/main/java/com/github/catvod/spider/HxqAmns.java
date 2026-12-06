package com.github.catvod.spider;

import android.app.Application;
import android.content.Context;

import com.github.catvod.crawler.Spider;
import com.github.catvod.crawler.SpiderDebug;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

import dalvik.system.DexClassLoader;

/**
 * csp_HxqAmns。
 * <p>
 * Hxq 是 App 接口（hxqapi.hiyun.tv），请求签名和响应 AES 解密都依赖
 * awenc 原生库里的 hxqSign，属于 VM 保护代码，纯 Java 无法等价实现。
 * <p>
 * 因此这里采用“官方 Amns 壳”方案：
 * 1. 下载官方壳 APK，取出其中的 classes.dex（约 77KB，只含加载器）；
 * 2. 用 DexClassLoader 加载官方壳里的 HxqAmns / AowuShinidie / NativeAmns；
 * 3. 官方壳会自行下载 woshinidie.jar，加载 awdm 原生库、解密 aowunnn.amns，
 *    再实例化真正的 com.github.catvod.spider.Hxq；
 * 4. 本类把所有 Spider 调用原样转发给真正的 Hxq。
 * <p>
 * 这样既不需要逆向 awenc 的 VM，也不需要把私钥写死。
 */
public class HxqAmns extends Spider {

    private static final String SHELL_URL = "https://nos.netease.com/vcloud-statistic/nrtc/88d66077-6094-417f-9ed5-0d838d489389.png";
    private static final String UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/148.0.0.0 Safari/537.36";

    private static volatile Class<?> shellInit;

    private Spider real;

    @Override
    public void init(Context context, String extend) throws Exception {
        // 仓库的 Init 负责启动本地代理服务（Launcher.startServer）。
        // 列表/详情走直连不受影响，但播放地址是 127.0.0.1:port/proxy，
        // 服务没起来时 Proxy.getUrl() 的 port 为 -1，播放必挂。此调用幂等。
        try {
            Context app = context;
            if (!(app instanceof Application)) {
                Context ctx = context.getApplicationContext();
                if (ctx instanceof Application) app = ctx;
            }
            Init.init(app);
        } catch (Throwable e) {
            SpiderDebug.log("HxqAmns 启动本地代理失败: " + rootMessage(e));
        }
        if (real == null) {
            try {
                real = load(context);
            } catch (Throwable e) {
                // 只影响本源。若向上抛，宿主会把整个 custom_spider.jar 判为不可用，
                // 连累同 jar 的其它源（日志里的“JAR 暂时不可用”）。
                SpiderDebug.log("HxqAmns 初始化失败: " + rootMessage(e));
                return;
            }
        }
        try {
            real.init(context, extend);
        } catch (Throwable e) {
            SpiderDebug.log("HxqAmns real.init 失败: " + rootMessage(e));
        }
    }

    private static String rootMessage(Throwable e) {
        Throwable t = e;
        while (t.getCause() != null && t.getCause() != t) t = t.getCause();
        return t.getClass().getSimpleName() + ": " + t.getMessage();
    }

    private Spider load(Context context) throws Exception {
        File dir = new File(context.getCacheDir(), "amns");
        if (!dir.exists() && !dir.mkdirs()) throw new IOException("无法创建目录: " + dir);

        File apk = new File(dir, "shell.apk");
        File dex = new File(dir, "classes.dex");
        if (!dex.exists() || dex.length() < 50000) {
            if (!apk.exists() || apk.length() < 50000) download(SHELL_URL, apk);
            unzip(apk, "classes.dex", dex);
        }

        DexClassLoader loader = new DexClassLoader(dex.getAbsolutePath(), dir.getAbsolutePath(), null, HxqAmns.class.getClassLoader()) {
            @Override
            protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
                if (name.startsWith("com.github.catvod.spider.") && !"com.github.catvod.spider.Proxy".equals(name)) {
                    try {
                        Class<?> cls = findClass(name);
                        if (resolve) resolveClass(cls);
                        return cls;
                    } catch (ClassNotFoundException ignored) {
                    }
                }
                return super.loadClass(name, resolve);
            }
        };

        // 壳的加载链路：HxqAmns -> AowuShinidie 构造器 -> Init.getSpider ->
        // NativeAmns 静态初始化 -> Init.context().getCacheDir()。
        // 必须先调用壳的 Init.init(context) 注入 Application，否则 context 为 null 会 NPE。
        Class<?> init = loader.loadClass("com.github.catvod.spider.Init");
        Context app = context;
        if (!(app instanceof Application)) {
            Context ctx = context.getApplicationContext();
            if (ctx instanceof Application) app = ctx;
        }
        Method initMethod = init.getMethod("init", Context.class);
        try {
            initMethod.invoke(null, app);
        } catch (InvocationTargetException e) {
            String msg = rootMessage(e);
            SpiderDebug.log("HxqAmns Init.init 失败根因: " + msg);
            throw new IllegalStateException("HxqAmns Init.init 失败: " + msg);
        }
        shellInit = init;

        Class<?> cls = loader.loadClass("com.github.catvod.spider.HxqAmns");
        return (Spider) cls.newInstance();
    }

    /**
     * 壳的原生代理入口。宿主收到的 proxy:// 请求（或 Proxy.getUrl() 生成的
     * 127.0.0.1:9978/proxy?do=... 请求）由 Proxy.proxy 分发到这里，
     * 最终等价于原版壳 Proxy.proxy -> Init.proxyInvoke。
     */
    public static Object[] proxy(Map<String, String> params) {
        Class<?> init = shellInit;
        if (init == null) return null;
        try {
            Method method = init.getMethod("proxyInvoke", Map.class);
            return (Object[]) method.invoke(null, params);
        } catch (Throwable e) {
            SpiderDebug.log("HxqAmns proxy error: " + e);
            return null;
        }
    }

    private void download(String url, File file) throws IOException {
        HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
        conn.setConnectTimeout(15000);
        conn.setReadTimeout(60000);
        conn.setInstanceFollowRedirects(true);
        conn.setRequestProperty("User-Agent", UA);
        try {
            int code = conn.getResponseCode();
            if (code < 200 || code >= 300) throw new IOException("下载壳失败: HTTP " + code);
            try (InputStream in = conn.getInputStream(); OutputStream out = new FileOutputStream(file)) {
                copy(in, out);
            }
        } finally {
            conn.disconnect();
        }
    }

    private void unzip(File zip, String entry, File target) throws IOException {
        ZipFile zf = new ZipFile(zip);
        try {
            ZipEntry ze = zf.getEntry(entry);
            if (ze == null) throw new IOException("壳 APK 中缺少 " + entry);
            File tmp = new File(target.getAbsolutePath() + ".tmp");
            try (InputStream in = zf.getInputStream(ze); OutputStream out = new FileOutputStream(tmp)) {
                copy(in, out);
            }
            if (target.exists()) target.delete();
            if (!tmp.renameTo(target)) throw new IOException("写入 dex 失败: " + target);
        } finally {
            zf.close();
        }
    }

    private void copy(InputStream in, OutputStream out) throws IOException {
        byte[] buffer = new byte[8192];
        int read;
        while ((read = in.read(buffer)) != -1) out.write(buffer, 0, read);
    }

    @Override
    public String homeContent(boolean filter) throws Exception {
        return real == null ? "" : real.homeContent(filter);
    }

    @Override
    public String homeVideoContent() throws Exception {
        return real == null ? "" : real.homeVideoContent();
    }

    /**
     * 壳的 AowuShinidie 声明了 liveContent，但仓库 Spider 基类没有，
     * 这里补齐转发，行为与原版一致。
     */
    public String liveContent(String url) throws Exception {
        if (real == null) return "";
        try {
            return (String) real.getClass().getMethod("liveContent", String.class).invoke(real, url);
        } catch (NoSuchMethodException e) {
            return "";
        }
    }

    @Override
    public String categoryContent(String tid, String pg, boolean filter, HashMap<String, String> extend) throws Exception {
        return real == null ? "" : real.categoryContent(tid, pg, filter, extend);
    }

    @Override
    public String detailContent(List<String> ids) throws Exception {
        return real == null ? "" : real.detailContent(ids);
    }

    @Override
    public String searchContent(String key, boolean quick) throws Exception {
        return real == null ? "" : real.searchContent(key, quick);
    }

    @Override
    public String searchContent(String key, boolean quick, String pg) throws Exception {
        return real == null ? "" : real.searchContent(key, quick, pg);
    }

    @Override
    public String playerContent(String flag, String id, List<String> vipFlags) throws Exception {
        if (real == null) return "";
        String result = real.playerContent(flag, id, vipFlags);
        SpiderDebug.log("HxqAmns playerContent flag=" + flag + " id=" + id + " vip=" + vipFlags + " -> " + result);
        return result;
    }

    @Override
    public String action(String action) {
        return real == null ? "" : real.action(action);
    }

    @Override
    public boolean isVideoFormat(String url) throws Exception {
        return real != null && real.isVideoFormat(url);
    }

    @Override
    public boolean manualVideoCheck() throws Exception {
        return real != null && real.manualVideoCheck();
    }

    @Override
    public Object[] proxyLocal(Map<String, String> params) throws Exception {
        Object[] result = proxy(params);
        if (result != null) return result;
        return real == null ? null : real.proxyLocal(params);
    }

    @Override
    public void destroy() {
        try {
            if (real != null) real.destroy();
        } catch (Throwable ignored) {
        }
        real = null;
    }
}
