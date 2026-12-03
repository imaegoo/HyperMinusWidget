package io.github.imaegoo.hyperminuswidget;

import android.content.ComponentName;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageInfo;
import android.os.Bundle;
import android.util.Log;

import androidx.annotation.NonNull;

import java.lang.reflect.Method;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;

import io.github.libxposed.api.XposedModule;

/**
 * HyperOS 4: allow any Android widget to be dragged to the -1 screen (App Vault).
 *
 * <p>The launcher and the assistant both decide whether a widget is MIUI-capable by
 * reading the receiver metadata key {@code miuiWidget}. Third-party widget providers
 * never declare it, so the -1 screen drop target is not even shown while dragging.
 *
 * <p>This module adds {@code miuiWidget=true} to the metadata of every receiver that
 * declares {@code android.appwidget.provider}, inside both {@code com.miui.home} and
 * {@code com.miui.personalassistant}. No other behaviour is changed.
 */
public class HookEntry extends XposedModule {
    private static final String TAG = "HyperMinusWidget";
    private static final String KEY_WIDGET_PROVIDER = "android.appwidget.provider";
    private static final String KEY_MIUI_WIDGET = "miuiWidget";
    private static final Set<String> LOGGED = Collections.synchronizedSet(new HashSet<>());

    @Override
    public void onPackageLoaded(@NonNull PackageLoadedParam param) {
        String pkg = param.getPackageName();
        if (!"com.miui.home".equals(pkg) && !"com.miui.personalassistant".equals(pkg)) {
            return;
        }

        ClassLoader cl = param.getDefaultClassLoader();
        log(Log.INFO, TAG, pkg + " loaded, installing widget metadata hooks", null);

        Class<?> pmClass = resolvePackageManagerClass(cl);
        if (pmClass == null) {
            log(Log.WARN, TAG, "ApplicationPackageManager not found in " + pkg, null);
            return;
        }

        hookMethod(pmClass, "getReceiverInfo");
        hookMethod(pmClass, "getReceiverInfoAsUser");
        hookMethod(pmClass, "getPackageInfo");
        hookMethod(pmClass, "getPackageInfoAsUser");

        log(Log.INFO, TAG, pkg + " hook installation finished", null);
    }

    /**
     * ApplicationPackageManager is a hidden framework class; on some builds it may be
     * renamed. Fall back to the concrete class of the process PackageManager instance.
     */
    private Class<?> resolvePackageManagerClass(ClassLoader cl) {
        try {
            return Class.forName("android.app.ApplicationPackageManager", false, cl);
        } catch (Throwable ignored) {
            // Fall through.
        }
        try {
            Class<?> activityThread = Class.forName("android.app.ActivityThread", false, cl);
            Object app = activityThread.getMethod("currentApplication").invoke(null);
            if (app != null) {
                Object pm = app.getClass().getMethod("getPackageManager").invoke(app);
                if (pm != null) {
                    return pm.getClass();
                }
            }
        } catch (Throwable t) {
            log(Log.WARN, TAG, "failed to resolve PackageManager class", t);
        }
        return null;
    }

    private void hookMethod(Class<?> pmClass, String methodName) {
        int installed = 0;
        for (Method method : pmClass.getDeclaredMethods()) {
            if (!methodName.equals(method.getName()) || !isTarget(methodName, method)) {
                continue;
            }

            String id = "pm:" + methodName + "/" + method.getParameterCount();
            hook(method).setId(id).intercept(chain -> {
                Object result = chain.proceed();
                patchResult(result);
                return result;
            });
            installed++;
            log(Log.INFO, TAG, "hooked " + methodName + "/" + method.getParameterCount(), null);
        }

        if (installed == 0) {
            log(Log.WARN, TAG, "target not found: " + methodName, null);
        }
    }

    private static boolean isTarget(String methodName, Method method) {
        Class<?>[] params = method.getParameterTypes();
        if (params.length == 0) {
            return false;
        }

        if ("getReceiverInfo".equals(methodName) || "getReceiverInfoAsUser".equals(methodName)) {
            return method.getReturnType() == ActivityInfo.class
                    && params[0] == ComponentName.class;
        }
        if ("getPackageInfo".equals(methodName) || "getPackageInfoAsUser".equals(methodName)) {
            return method.getReturnType() == PackageInfo.class
                    && params[0] == String.class;
        }
        return false;
    }

    private void patchResult(Object result) {
        if (result instanceof ActivityInfo) {
            patchActivityInfo((ActivityInfo) result);
        } else if (result instanceof PackageInfo) {
            ActivityInfo[] receivers = ((PackageInfo) result).receivers;
            if (receivers != null) {
                for (ActivityInfo info : receivers) {
                    patchActivityInfo(info);
                }
            }
        }
    }

    /** Mark an app widget provider receiver as a MIUI widget. */
    private void patchActivityInfo(ActivityInfo info) {
        if (info == null) {
            return;
        }

        Bundle metaData = info.metaData;
        if (metaData == null || !metaData.containsKey(KEY_WIDGET_PROVIDER)) {
            return;
        }
        if (metaData.getBoolean(KEY_MIUI_WIDGET, false)) {
            return;
        }

        try {
            metaData.putBoolean(KEY_MIUI_WIDGET, true);

            String key = info.packageName + "/" + info.name;
            if (LOGGED.size() < 40 && LOGGED.add(key)) {
                log(Log.INFO, TAG, "marked widget provider: " + key, null);
            }
        } catch (Throwable t) {
            log(Log.WARN, TAG, "failed to mark " + info.packageName + "/" + info.name, t);
        }
    }
}
