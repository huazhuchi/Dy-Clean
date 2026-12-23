package io.github.huazhuchi.dyclean;

import android.content.Context;

import java.lang.reflect.Method;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

/** 目标进程内的共享状态：收集到的 cid、学到的删除模板、回放标记。 */
final class CleanerStore {
    /** 从评论列表响应里收集到的评论 id。 */
    static final Set<String> CIDS = new LinkedHashSet<>();

    /** 手动删一条评论时学到的删除参数 Map（副本）与 cid 字段名/原值。 */
    static volatile Map<String, Object> delMap;
    static volatile String delCidKey;
    static volatile String delCid;

    /** 删除接口方法（X.0e5g.LIZ(Map, Continuation)）。 */
    static volatile Method delMethod;

    /** 回放时在本线程置 true，避免把我们自己发出的删除又当成"手动删除"去改模板。 */
    static final ThreadLocal<Boolean> REPLAYING = ThreadLocal.withInitial(() -> Boolean.FALSE);

    static volatile boolean triggerInstalled;

    /** 目标进程 Application context（用来把状态/进度广播回模块 App 显示）。 */
    static volatile Context app;

    // ---- bytedance-retrofit 业务层（41.6.0 互动消息/发出的评论实际走的栈） ----
    /** Retrofit.create(Class) 产生的 Service 代理实例：interfaceName -> instance */
    static final Map<String, Object> SERVICES = new HashMap<>();
    /** 手动删除时抓到的：Service 接口、方法、调用参数、cid 在第几个参数 */
    static volatile Class<?> delSvcIface;
    static volatile Method delSvcMethod;
    static volatile Object[] delArgs;
    static volatile int delCidArg = -1;
    static volatile String delArgCid;
}
