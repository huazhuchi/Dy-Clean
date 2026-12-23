package io.github.huazhuchi.dyclean;

import android.content.Context;
import android.content.Intent;
import android.util.Log;

import java.lang.reflect.Field;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import io.github.libxposed.api.XposedInterface;

/**
 * 适配抖音 41.6.0 与 41.7.0 两套混淆名（两版结构一致）：
 *   通用网络执行器：LIZ(Request, Continuation) -> Result
 *   删除评论接口：  LIZ(Map, Continuation) -> Object
 *   成功响应：ResultOK.LIZ = Payload {int,int,String,String,Map,Object}
 *
 * 41.6.0: exec=X.0bma del=X.0bSn ok=X.0bBU payload=X.0biZ
 * 41.7.0: exec=X.0QLL del=X.0e5g ok=X.0QFQ payload=X.0dqH
 */
final class NetTap {
    private static final String TAG = "DyCleaner";
    private static final Pattern CID = Pattern.compile("\"(?:cid|comment_id)\"\\s*:\\s*\"([^\"]+)\"");

    private static final String[][] VARIANTS = {
            // {exec, del, okResult}
            {"X.0bma", "X.0bSn", "X.0bBU"},   // 41.6.0 (410601)
            {"X.0QLL", "X.0e5g", "X.0QFQ"},   // 41.7.0 (410701)
    };

    private static ClassLoader appCl;
    private static Class<?> contCls;
    private static Object emptyContext;
    private static String okResultClsName;
    private static String variantTag;
    private static final java.util.concurrent.atomic.AtomicInteger probe = new java.util.concurrent.atomic.AtomicInteger();
    private static volatile boolean retrofitReady;
    private static boolean installed;

    // ---------- 状态/进度回传模块 App（可视化） ----------

    static void notifyState() {
        Context c = CleanerStore.app;
        if (c == null) return;
        try {
            Intent i = new Intent(DouyinCleanerModule.ACTION_STATE);
            i.setPackage(DouyinCleanerModule.MODULE_PKG);
            i.putExtra("cids", CleanerStore.CIDS.size());
            i.putExtra("ready", CleanerStore.delSvcMethod != null
                    || CleanerStore.delMap != null || CleanerStore.delMethod != null);
            c.sendBroadcast(i);
        } catch (Throwable ignored) {}
    }

    private static void notifyProgress(int idx, int total, String cid, boolean ok) {
        notifyProgress(idx, total, cid, ok, false);
    }

    private static void notifyProgress(int idx, int total, String cid, boolean ok, boolean done) {
        Context c = CleanerStore.app;
        if (c == null) return;
        try {
            Intent i = new Intent(DouyinCleanerModule.ACTION_PROGRESS);
            i.setPackage(DouyinCleanerModule.MODULE_PKG);
            i.putExtra("idx", idx);
            i.putExtra("total", total);
            i.putExtra("cid", cid == null ? "" : cid);
            i.putExtra("ok", ok);
            i.putExtra("done", done);
            c.sendBroadcast(i);
        } catch (Throwable ignored) {}
    }

    private NetTap() {}

    static void install(XposedInterface xp, ClassLoader cl) {
        if (installed) return;
        installed = true;
        appCl = cl;
        try {
            emptyContext = Class.forName("kotlin.coroutines.EmptyCoroutineContext", false, cl)
                    .getField("INSTANCE").get(null);
        } catch (Throwable t) {
            Log.w(TAG, "EmptyCoroutineContext: " + t);
        }
        for (String[] v : VARIANTS) {
            if (tryVariant(xp, v[0], v[1], v[2])) {
                variantTag = v[0] + "/" + v[1];
                Log.i(TAG, "variant matched: " + variantTag);
                break;
            }
        }
        if (variantTag == null) Log.e(TAG, "没有匹配到任何已知版本的混淆类（抖音版本变了吗）");
        installRetrofitTap(xp);
        installRetrofitCreateTap(xp);
    }

    // ==================== bytedance-retrofit 通用嗅探 ====================
    // com.bytedance.retrofit2.SsHttpCall.getResponseWithInterceptorChain() -> SsResponse
    // com.bytedance.retrofit2.RequestFactory.toResponse(TypedInput) -> Object
    private static final String RT_HTTPCALL = "com.bytedance.retrofit2.SsHttpCall";
    private static final String RT_REQFACTORY = "com.bytedance.retrofit2.RequestFactory";
    private static final String RT_TYPEDINPUT = "com.bytedance.retrofit2.mime.TypedInput";
    private static final ThreadLocal<String> CUR_URL = new ThreadLocal<>();

    private static void installRetrofitTap(XposedInterface xp) {
        try {
            Class<?> hc = Class.forName(RT_HTTPCALL, false, appCl);
            Method getResp = hc.getDeclaredMethod("getResponseWithInterceptorChain");
            getResp.setAccessible(true);
            xp.hook(getResp).intercept(chain -> {
                String url = "";
                try {
                    Object callObj = chain.getThisObject();
                    Object req = call(callObj, "request");
                    if (req != null) url = String.valueOf(call(req, "getUrl"));
                } catch (Throwable ignored) {}
                CUR_URL.set(url);
                try {
                    Object res = chain.proceed();
                    Log.i(TAG, "RTRQ " + clip(url, 220));
                    try { inspectRetrofitCall(chain.getThisObject(), url); } catch (Throwable ignored) {}
                    return res;
                } finally {
                    CUR_URL.remove();
                }
            });
            Log.i(TAG, "retrofit request tap installed");
            retrofitReady = true;
        } catch (Throwable t) {
            Log.w(TAG, "retrofit request tap fail: " + t);
        }

        try {
            Class<?> rf = Class.forName(RT_REQFACTORY, false, appCl);
            Method toResp = null;
            for (Method m : rf.getDeclaredMethods()) {
                if (m.getName().equals("toResponse") && m.getParameterCount() == 1) { toResp = m; break; }
            }
            if (toResp == null) { Log.w(TAG, "RequestFactory.toResponse not found"); return; }
            toResp.setAccessible(true);
            final Method fToResp = toResp;
            final Class<?> tiCls = Class.forName(RT_TYPEDINPUT, false, appCl);
            xp.hook(fToResp).intercept(chain -> {
                Object typed = chain.getArg(0);
                String url = CUR_URL.get();
                // 只处理评论相关接口的响应，其他请求（支付/消息/登录等）一律原样放行，避免影响业务
                if (typed == null || url == null || !url.toLowerCase().contains("comment")) {
                    return chain.proceed();
                }
                Object wrapped = null;
                try {
                    long len = -1;
                    try { len = ((Number) call(typed, "length")).longValue(); } catch (Throwable ignored) {}
                    if (len < 0 || len <= 1_200_000L) {
                        byte[] bytes = readTyped(typed);
                        String s = new String(bytes, StandardCharsets.UTF_8);
                        if (s.contains("\"cid\"") || s.contains("\"comment_id\"")) {
                            int added = 0;
                            Matcher mm = CID.matcher(s);
                            while (mm.find()) { if (CleanerStore.CIDS.add(mm.group(1))) added++; }
                            Log.i(TAG, "RTJSON " + clip(url, 160)
                                    + " | +" + added + " cid total=" + CleanerStore.CIDS.size()
                                    + " | " + clip(s, 300));
                            if (added > 0) notifyState();
                        }
                        wrapped = wrapTyped(tiCls, typed, bytes);
                    }
                } catch (Throwable t) {
                    Log.w(TAG, "toResponse prep: " + t);
                }
                // proceedWith 的异常（如服务端错误）必须原样抛给上层，不能再次 proceed
                if (wrapped != null) {
                    return chain.proceedWith(chain.getThisObject(), new Object[]{wrapped});
                }
                return chain.proceed();
            });
            Log.i(TAG, "retrofit response tap installed");
        } catch (Throwable t) {
            Log.w(TAG, "retrofit response tap fail: " + t);
        }
    }

    /** 抓 Retrofit 业务层信息：接口类#方法、参数、相对 URL；遇到删除接口就存模板。 */
    private static void inspectRetrofitCall(Object ssCall, String url) {
        if (url == null || !url.toLowerCase().contains("comment")) return;
        try {
            Object rf = fieldOf(ssCall, "requestFactory");
            Object mObj = rf == null ? null : fieldOf(rf, "method");
            Method m = (mObj instanceof Method) ? (Method) mObj : null;
            Object relObj = rf == null ? null : fieldOf(rf, "relativeUrl");
            Object argsObj = fieldOf(ssCall, "args");

            StringBuilder sb = new StringBuilder();
            if (m != null) {
                sb.append(m.getDeclaringClass().getName()).append('#').append(m.getName()).append('(');
                for (Class<?> p : m.getParameterTypes()) sb.append(p.getSimpleName()).append(',');
                sb.append(")->").append(m.getReturnType().getName());
            }
            sb.append(" rel=").append(relObj);
            sb.append(" args=").append(argsToString(argsObj));
            Log.i(TAG, "RTCALL " + clip(sb.toString(), 900));

            if (url.contains("comment/delete") && CleanerStore.delSvcMethod == null && m != null) {
                CleanerStore.delSvcIface = m.getDeclaringClass();
                CleanerStore.delSvcMethod = m;
                Object[] copy = copyArgs(argsObj);
                CleanerStore.delArgs = copy;
                int idx = -1;
                String val = null;
                if (copy != null) {
                    for (int i = 0; i < copy.length; i++) {
                        if (copy[i] instanceof String && CleanerStore.CIDS.contains(copy[i])) {
                            idx = i; val = (String) copy[i]; break;
                        }
                    }
                }
                CleanerStore.delCidArg = idx;
                CleanerStore.delArgCid = val;
                Log.i(TAG, "DELETE TEMPLATE (retrofit): svc=" + CleanerStore.delSvcIface.getName()
                        + " method=" + m.getName() + " cidArgIndex=" + idx + " cid=" + val);
                notifyState();
            }
        } catch (Throwable t) {
            Log.w(TAG, "inspectRetrofitCall: " + t);
        }
    }

    private static Object[] copyArgs(Object argsObj) {
        if (!(argsObj instanceof Object[])) return null;
        Object[] src = (Object[]) argsObj;
        Object[] copy = new Object[src.length];
        System.arraycopy(src, 0, copy, 0, src.length);
        return copy;
    }

    private static String argsToString(Object argsObj) {
        if (!(argsObj instanceof Object[])) return String.valueOf(argsObj);
        Object[] a = (Object[]) argsObj;
        StringBuilder sb = new StringBuilder("[");
        for (int i = 0; i < a.length; i++) {
            if (i > 0) sb.append(", ");
            Object v = a[i];
            sb.append(i).append('=').append(v == null ? "null" : clip(String.valueOf(v), 120));
        }
        return sb.append(']').toString();
    }

    /** 捕 Retrofit.create 产出的 Service 代理实例，供回放调用。 */
    private static void installRetrofitCreateTap(XposedInterface xp) {
        try {
            Class<?> rc = Class.forName("com.bytedance.retrofit2.Retrofit", false, appCl);
            Method create = null;
            for (Method m : rc.getDeclaredMethods()) {
                if (m.getName().equals("create") && m.getParameterCount() == 1
                        && m.getParameterTypes()[0] == Class.class) {
                    create = m; break;
                }
            }
            if (create == null) { Log.w(TAG, "Retrofit.create(Class) not found"); return; }
            create.setAccessible(true);
            xp.hook(create).intercept(chain -> {
                Object svc = chain.proceed();
                try {
                    Object iface = chain.getArg(0);
                    if (svc != null && iface instanceof Class) {
                        CleanerStore.SERVICES.put(((Class<?>) iface).getName(), svc);
                    }
                } catch (Throwable ignored) {}
                return svc;
            });
            Log.i(TAG, "retrofit create tap installed");
        } catch (Throwable t) {
            Log.w(TAG, "retrofit create tap fail: " + t);
        }
    }

    private static byte[] readTyped(Object typed) throws Exception {
        java.io.InputStream in = (java.io.InputStream) call(typed, "in");
        java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
        try { in.close(); } catch (Throwable ignored) {}
        return bos.toByteArray();
    }

    private static Object wrapTyped(Class<?> tiCls, Object original, byte[] bytes) {
        InvocationHandler h = (proxy, method, args) -> {
            switch (method.getName()) {
                case "in": return new java.io.ByteArrayInputStream(bytes);
                case "length": return (long) bytes.length;
                case "mimeType": return call(original, "mimeType");
                case "toString": return "DyTypedInput";
                case "hashCode": return System.identityHashCode(proxy);
                case "equals": return proxy == (args == null ? null : args[0]);
                default: return null;
            }
        };
        return Proxy.newProxyInstance(appCl, new Class<?>[]{tiCls}, h);
    }

    private static Method findExecMethod(Class<?> c) {
        for (Method m : c.getDeclaredMethods()) {
            if (!m.getName().equals("LIZ") || m.getParameterCount() != 2) continue;
            String p1 = m.getParameterTypes()[1].getName();
            if (p1.endsWith("Continuation") || p1.endsWith("kotlin.coroutines.Continuation")) return m;
        }
        return null;
    }

    private static Method findDelMethod(Class<?> c) {
        for (Method m : c.getDeclaredMethods()) {
            if (!m.getName().equals("LIZ") || m.getParameterCount() != 2) continue;
            if (m.getParameterTypes()[0] == Map.class
                    && m.getParameterTypes()[1].getName().endsWith("Continuation")) return m;
        }
        return null;
    }

    private static boolean tryVariant(XposedInterface xp, String execCls, String delCls, String okCls) {
        try {
            Class<?> ec = Class.forName(execCls, false, appCl);
            Method execM = findExecMethod(ec);
            if (execM == null) return false;
            Class<?> dc = Class.forName(delCls, false, appCl);
            Method delM = findDelMethod(dc);
            if (delM == null) return false;

            execM.setAccessible(true);
            delM.setAccessible(true);
            contCls = execM.getParameterTypes()[1];
            okResultClsName = okCls;

            // 1) 通用网络执行器 hook：抓评论列表响应里的 cid
            xp.hook(execM).intercept(chain -> {
                List<Object> args = chain.getArgs();
                Object req = args.get(0);
                Object cont = args.get(1);
                String desc = describeRequest(req);
                boolean interesting = desc.toLowerCase().contains("comment");
                if (interesting) Log.i(TAG, "REQ " + clip(desc, 700));
                else if (probe.getAndIncrement() < 6) Log.i(TAG, "probe " + clip(desc, 300));
                if (interesting && cont != null) {
                    Object wrapped = wrapContinuation(cont, r -> onResult(desc, r));
                    Object[] na = args.toArray();
                    na[1] = wrapped;
                    return chain.proceedWith(chain.getThisObject(), na);
                }
                return chain.proceed();
            });

            // 2) 删除接口 hook：学模板 + 回放
            CleanerStore.delMethod = delM;
            xp.hook(delM).intercept(chain -> {
                if (!CleanerStore.REPLAYING.get()) {
                    try { onManualDelete(chain.getArgs().get(0)); } catch (Throwable t) { Log.w(TAG, "onManualDelete: " + t); }
                }
                return chain.proceed();
            });
            Log.i(TAG, "hooks installed: exec=" + execM + " del=" + delM);
            return true;
        } catch (Throwable t) {
            Log.w(TAG, "variant " + execCls + " miss: " + t);
            return false;
        }
    }

    // ---------- 请求描述 & 响应解析 ----------

    private static String describeRequest(Object req) {
        StringBuilder sb = new StringBuilder();
        try {
            Object u = call(req, "LIZ");
            if (u != null) sb.append("u=").append(u);
        } catch (Throwable ignored) {}
        appendField(sb, req, "path");
        appendField(sb, req, "LIZIZ");
        appendField(sb, req, "LIZJ");
        appendField(sb, req, "LIZLLL");
        appendField(sb, req, "LJ");
        return sb.toString();
    }

    private static void onResult(String desc, Object result) {
        try {
            if (result == null) return;
            String cn = result.getClass().getName();
            if (result instanceof Throwable || cn.contains("Failure")) {
                Log.w(TAG, "RESP FAIL " + clip(desc, 200) + " => " + clip(String.valueOf(result), 200));
                return;
            }
            String dump = dumpResult(result);
            int added = 0;
            Matcher m = CID.matcher(dump);
            while (m.find()) {
                if (CleanerStore.CIDS.add(m.group(1))) added++;
            }
            Log.i(TAG, "RESP " + clip(desc, 150) + " | " + clip(dump, 800)
                    + " | +" + added + " cid, total=" + CleanerStore.CIDS.size());
            if (added > 0) notifyState();
        } catch (Throwable t) {
            Log.w(TAG, "onResult: " + t);
        }
    }

    private static String dumpResult(Object result) {
        StringBuilder sb = new StringBuilder();
        try {
            if (okResultClsName != null && result.getClass().getName().equals(okResultClsName)) {
                Object payload = fieldOf(result, "LIZ");
                if (payload != null) {
                    sb.append("i1=").append(fieldOf(payload, "LIZ"))
                      .append(" i2=").append(fieldOf(payload, "LIZIZ"))
                      .append(" s1=").append(clip(String.valueOf(fieldOf(payload, "LIZJ")), 300))
                      .append(" s2=").append(clip(String.valueOf(fieldOf(payload, "LIZLLL")), 300))
                      .append(" map=").append(clip(String.valueOf(fieldOf(payload, "LJ")), 300))
                      .append(" obj=").append(clip(String.valueOf(fieldOf(payload, "LJFF")), 300));
                }
            } else {
                sb.append(result);
            }
        } catch (Throwable t) {
            sb.append(result);
        }
        return sb.toString();
    }

    // ---------- 删除：学模板 + 回放 ----------

    private static void onManualDelete(Object mapObj) {
        if (!(mapObj instanceof Map)) {
            Log.i(TAG, "delete arg0 not Map: " + String.valueOf(mapObj));
            return;
        }
        Map<?, ?> src = (Map<?, ?>) mapObj;
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<?, ?> e : src.entrySet()) {
            sb.append(e.getKey()).append('=').append(e.getValue()).append(", ");
        }
        Log.i(TAG, "DELETE MAP { " + clip(sb.toString(), 500) + " }");

        if (CleanerStore.delMap != null) return;
        HashMap<String, Object> copy = new HashMap<>();
        for (Map.Entry<?, ?> e : src.entrySet()) copy.put(String.valueOf(e.getKey()), e.getValue());
        String cidKey = null;
        for (String k : copy.keySet()) {
            String lk = k.toLowerCase();
            if (lk.equals("cid") || lk.equals("comment_id") || lk.endsWith("_cid")) { cidKey = k; break; }
        }
        if (cidKey == null) { Log.w(TAG, "删除参数里没找到 cid 字段，先不建模板"); return; }
        CleanerStore.delMap = copy;
        CleanerStore.delCidKey = cidKey;
        CleanerStore.delCid = String.valueOf(copy.get(cidKey));
        Log.i(TAG, "learned delete template: cidKey=" + cidKey + " cid=" + CleanerStore.delCid);
    }

    private static final java.util.concurrent.atomic.AtomicBoolean BUSY =
            new java.util.concurrent.atomic.AtomicBoolean(false);

    static int replayAll() {
        if (!BUSY.compareAndSet(false, true)) {
            Log.w(TAG, "已有清理任务在进行，忽略本次触发");
            return -2;
        }
        try {
            return replayAllInner();
        } finally {
            BUSY.set(false);
        }
    }

    private static int replayAllInner() {
        if (CleanerStore.delSvcMethod == null) ensureSvcTemplate();
        if (CleanerStore.delSvcMethod != null && CleanerStore.delSvcIface != null) {
            return replayViaService();
        }
        if (CleanerStore.delMap == null || CleanerStore.delMethod == null) {
            Log.w(TAG, "还没有删除模板：请先在抖音里手动删 1 条评论");
            return -1;
        }
        if (CleanerStore.CIDS.isEmpty()) {
            Log.w(TAG, "没有任何 cid：先在抖音里打开/刷新一下评论列表");
            return -1;
        }
        int ok = 0;
        for (String cid : new ArrayList<>(CleanerStore.CIDS)) {
            if (cid.equals(CleanerStore.delCid)) continue;
            try {
                HashMap<String, Object> m = new HashMap<>(CleanerStore.delMap);
                m.put(CleanerStore.delCidKey, cid);
                CleanerStore.REPLAYING.set(Boolean.TRUE);
                Object r;
                try {
                    r = CleanerStore.delMethod.invoke(null, m, newContinuation(
                            res -> Log.i(TAG, "replay resp " + cid + " => " + clip(String.valueOf(res), 200))));
                } finally {
                    CleanerStore.REPLAYING.set(Boolean.FALSE);
                }
                ok++;
                Log.i(TAG, "replayed delete cid=" + cid + " (" + ok + "/" + CleanerStore.CIDS.size()
                        + ") ret=" + clip(String.valueOf(r), 80));
                Thread.sleep(300);
            } catch (Throwable t) {
                Log.w(TAG, "replay fail cid=" + cid + ": " + t);
            }
        }
        Log.i(TAG, "replay done ok=" + ok + "/" + CleanerStore.CIDS.size());
        return ok;
    }

    /** 通过 Retrofit Service 代理回放删除（41.6.0 互动消息那条栈）。 */
    private static int replayViaService() {
        Object svc = CleanerStore.SERVICES.get(CleanerStore.delSvcIface.getName());
        if (svc == null) {
            Log.w(TAG, "未捕获到 Service 实例: " + CleanerStore.delSvcIface.getName()
                    + "（已知: " + CleanerStore.SERVICES.keySet() + "）");
            return -1;
        }
        if (CleanerStore.CIDS.isEmpty()) {
            Log.w(TAG, "没有任何 cid：先在抖音里打开/刷新一下评论列表");
            return -1;
        }
        if (CleanerStore.delCidArg < 0 || CleanerStore.delArgs == null) {
            Log.w(TAG, "未识别 cid 参数位置，args="
                    + (CleanerStore.delArgs == null ? "null" : java.util.Arrays.deepToString(CleanerStore.delArgs)));
            return -1;
        }
        int ok = 0;
        final int total = CleanerStore.CIDS.size();
        notifyProgress(0, total, "", true);
        for (String cid : new ArrayList<>(CleanerStore.CIDS)) {
            if (cid.equals(CleanerStore.delArgCid)) continue;
            try {
                Object[] na = CleanerStore.delArgs.clone();
                na[CleanerStore.delCidArg] = cid;
                Object ret = CleanerStore.delSvcMethod.invoke(svc, na);
                String rs = ret == null ? "null" : ret.getClass().getName();
                boolean itemOk = true;
                if (ret != null) {
                    // RxJava2 Observable 是冷的，必须订阅才会真正发请求
                    try {
                        call(ret, "blockingSubscribe");
                        rs = rs + " [subscribed ok]";
                    } catch (Throwable st) {
                        rs = rs + " [subscribe err: " + clip(String.valueOf(st), 120) + "]";
                        itemOk = false;
                    }
                }
                ok++;
                Log.i(TAG, "svc replayed delete cid=" + cid + " (" + ok + "/" + CleanerStore.CIDS.size() + ") ret=" + rs);
                notifyProgress(ok, total, cid, itemOk);
                Thread.sleep(300);
            } catch (Throwable t) {
                Log.w(TAG, "svc replay fail cid=" + cid + ": " + t);
                notifyProgress(ok, total, cid, false);
            }
        }
        Log.i(TAG, "svc replay done ok=" + ok + "/" + CleanerStore.CIDS.size());
        notifyProgress(ok, total, "", true, true);
        notifyState();
        return ok;
    }

    /** 没手动删过（模板未学到）时，按 41.6.0 已知接口 X.1I2o#LJI(String) 兜底构造模板。 */
    private static void ensureSvcTemplate() {
        for (String k : new ArrayList<>(CleanerStore.SERVICES.keySet())) {
            try {
                Class<?> iface = Class.forName(k, false, appCl);
                for (Method m : iface.getMethods()) {
                    if (m.getName().equals("LJI") && m.getParameterCount() == 1
                            && m.getParameterTypes()[0] == String.class) {
                        CleanerStore.delSvcIface = iface;
                        CleanerStore.delSvcMethod = m;
                        CleanerStore.delArgs = new Object[]{""};
                        CleanerStore.delCidArg = 0;
                        CleanerStore.delArgCid = "\u0000";
                        Log.i(TAG, "fallback svc template: " + iface.getName() + "#LJI(String)");
                        notifyState();
                        return;
                    }
                }
            } catch (Throwable ignored) {}
        }
    }

    // ---------- 协程 Continuation 代理 ----------

    private static Object wrapContinuation(Object original, Consumer<Object> onResume) {
        InvocationHandler h = (proxy, method, args) -> {
            String mn = method.getName();
            if (mn.equals("getContext")) return call(original, "getContext");
            if (mn.equals("resumeWith")) {
                Object r = (args == null || args.length == 0) ? null : args[0];
                try { onResume.accept(r); } catch (Throwable ignored) {}
                return call(original, "resumeWith", r);
            }
            if (mn.equals("equals")) return proxy == (args == null ? null : args[0]);
            if (mn.equals("hashCode")) return System.identityHashCode(proxy);
            if (mn.equals("toString")) return "DyCleanerCont";
            return null;
        };
        return Proxy.newProxyInstance(appCl, new Class<?>[]{contCls}, h);
    }

    private static Object newContinuation(Consumer<Object> onResume) {
        InvocationHandler h = (proxy, method, args) -> {
            String mn = method.getName();
            if (mn.equals("getContext")) return emptyContext;
            if (mn.equals("resumeWith")) {
                if (onResume != null) { try { onResume.accept(args == null ? null : args[0]); } catch (Throwable ignored) {} }
                return null;
            }
            if (mn.equals("equals")) return proxy == (args == null ? null : args[0]);
            if (mn.equals("hashCode")) return System.identityHashCode(proxy);
            if (mn.equals("toString")) return "DyCleanerReplayCont";
            return null;
        };
        return Proxy.newProxyInstance(appCl, new Class<?>[]{contCls}, h);
    }

    // ---------- 反射/工具 ----------

    private static Object call(Object o, String name, Object... args) throws Exception {
        outer:
        for (Method m : o.getClass().getMethods()) {
            if (!m.getName().equals(name) || m.getParameterCount() != args.length) continue;
            Class<?>[] pt = m.getParameterTypes();
            for (int i = 0; i < pt.length; i++) {
                if (args[i] == null) { if (pt[i].isPrimitive()) continue outer; }
                else if (!wrap(pt[i]).isInstance(args[i])) continue outer;
            }
            m.setAccessible(true);
            return m.invoke(o, args);
        }
        throw new NoSuchMethodException(o.getClass().getName() + "." + name + "/" + args.length);
    }

    private static Object fieldOf(Object o, String name) throws Exception {
        Field f = o.getClass().getDeclaredField(name);
        f.setAccessible(true);
        return f.get(o);
    }

    private static void appendField(StringBuilder sb, Object o, String name) {
        try {
            Object v = fieldOf(o, name);
            if (v != null) sb.append(' ').append(name).append('=').append(v);
        } catch (Throwable ignored) {}
    }

    private static Class<?> wrap(Class<?> c) {
        if (!c.isPrimitive()) return c;
        if (c == int.class) return Integer.class;
        if (c == long.class) return Long.class;
        if (c == boolean.class) return Boolean.class;
        if (c == double.class) return Double.class;
        if (c == float.class) return Float.class;
        if (c == short.class) return Short.class;
        if (c == byte.class) return Byte.class;
        if (c == char.class) return Character.class;
        return c;
    }

    private static String clip(String s, int n) {
        if (s == null) return "null";
        return s.length() > n ? s.substring(0, n) + "..." : s;
    }
}
