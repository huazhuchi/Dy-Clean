package io.github.huazhuchi.dyclean;

import android.app.Application;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Build;
import android.util.Log;

import java.lang.reflect.Method;

import io.github.libxposed.api.XposedModule;
import io.github.libxposed.api.XposedModuleInterface.PackageReadyParam;

public class DouyinCleanerModule extends XposedModule {

    static final String TAG = "DyCleaner";

    /** 模块 App（也是广播接收方）的包名 */
    static final String MODULE_PKG = "io.github.huazhuchi.dyclean";
    /** 目标包名：如与手机上的实际包名不符，先改这里（用设置-应用信息或 pm list packages 看）。 */
    static final String TARGET = "com.ss.android.ugc.aweme";

    static final String ACTION_DELETE = MODULE_PKG + ".ACTION_DELETE";
    static final String ACTION_STATUS = MODULE_PKG + ".ACTION_STATUS";
    static final String ACTION_STATE = MODULE_PKG + ".ACTION_STATE";
    static final String ACTION_PROGRESS = MODULE_PKG + ".ACTION_PROGRESS";

    @Override
    public void onPackageReady(PackageReadyParam param) {
        if (!TARGET.equals(param.getPackageName())) return;
        ClassLoader cl = param.getClassLoader();
        Log.i(TAG, "module loaded into " + param.getPackageName());
        NetTap.install(this, cl);
        installTrigger();
    }

    private static volatile boolean receiverDone;

    /** 在目标进程注册动态广播：接收"清理/查状态"，并把状态/进度回传给模块 App 显示。 */
    private void installTrigger() {
        if (CleanerStore.triggerInstalled) return;
        CleanerStore.triggerInstalled = true;
        try {
            Method m = Application.class.getDeclaredMethod("onCreate");
            hook(m).intercept(chain -> {
                Object r = chain.proceed();
                if (receiverDone) return r;
                try {
                    Context app = (Context) chain.getThisObject();
                    CleanerStore.app = app;

                    BroadcastReceiver br = new BroadcastReceiver() {
                        @Override public void onReceive(Context c, Intent i) {
                            String act = i == null ? null : i.getAction();
                            if (ACTION_STATUS.equals(act)) {
                                NetTap.notifyState();
                                return;
                            }
                            Log.i(TAG, "trigger received, cids=" + CleanerStore.CIDS.size());
                            new Thread(NetTap::replayAll, "dy-batch").start();
                        }
                    };
                    IntentFilter f = new IntentFilter();
                    f.addAction(ACTION_DELETE);
                    f.addAction(ACTION_STATUS);
                    if (Build.VERSION.SDK_INT >= 33) {
                        app.registerReceiver(br, f, Context.RECEIVER_EXPORTED);
                    } else {
                        app.registerReceiver(br, f);
                    }
                    receiverDone = true;
                    Log.i(TAG, "trigger receiver registered");
                    NetTap.notifyState();
                } catch (Throwable t) {
                    Log.w(TAG, "register receiver fail", t);
                }
                return r;
            });
        } catch (Throwable t) {
            Log.w(TAG, "installTrigger fail", t);
        }
    }
}
