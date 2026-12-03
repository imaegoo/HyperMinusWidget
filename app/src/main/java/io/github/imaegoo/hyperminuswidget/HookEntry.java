package io.github.imaegoo.hyperminuswidget;

import android.content.ComponentName;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageInfo;
import android.os.Binder;
import android.os.Bundle;
import android.os.IBinder;
import android.os.SystemClock;
import android.util.Log;

import androidx.annotation.NonNull;

import java.lang.reflect.Method;
import java.util.Collections;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import io.github.libxposed.api.XposedModule;

/**
 * HyperOS 4: allow any Android widget to be dragged to the -1 screen (App Vault).
 *
 * <p>The launcher and the assistant decide whether a widget is MIUI-capable by reading the
 * receiver metadata key {@code miuiWidget}. Third-party widget providers never declare it, so
 * the -1 screen drop target is not shown while dragging.
 *
 * <p>HyperOS 4's launcher is a Flutter/Rust process started from a child zygote; Xposed cannot
 * inject into it. Instead we patch the metadata at its source: the PackageManager service in
 * {@code system_server}. Every client (launcher, assistant, any app) then sees
 * {@code miuiWidget=true} for every app widget provider.
 */
public class HookEntry extends XposedModule {
    private static final String TAG = "HyperMinusWidget";
    private static final String SYSTEM_SERVER = "android";
    private static final String KEY_WIDGET_PROVIDER = "android.appwidget.provider";
    private static final String KEY_MIUI_WIDGET = "miuiWidget";
    private static final Set<String> LOGGED = Collections.synchronizedSet(new HashSet<>());
    private static final Map<String, Boolean> BOUND_CACHE = new ConcurrentHashMap<>();
    private static final Map<String, Long> BOUND_CHECKED_AT = new ConcurrentHashMap<>();
    private static final long BOUND_CACHE_MS = 5000L;
    private static final long APP_UID_START = 10000L;
    private static ClassLoader systemClassLoader;

    /**
     * External IPackageManager entry point only. Internal services (AppWidgetServiceImpl,
     * launcher catalog) call ComputerEngine directly, so they keep seeing the real metadata;
     * this is what keeps third-party widgets visible in the home widget picker.
     */
    private static final String[] SYSTEM_PM_CLASSES = {
            "com.android.server.pm.IPackageManagerBase",
    };

    private static final String[] PM_METHODS = {
            "getReceiverInfo",
            "getReceiverInfoAsUser",
            "getActivityInfo",
            "getPackageInfo",
            "getPackageInfoAsUser",
            "generatePackageInfo",
    };

    @Override
    public void onPackageLoaded(@NonNull PackageLoadedParam param) {
        String pkg = param.getPackageName();
        boolean systemServer = SYSTEM_SERVER.equals(pkg);
        if (!systemServer && !"com.miui.home".equals(pkg)
                && !"com.miui.personalassistant".equals(pkg)) {
            return;
        }

        ClassLoader cl = param.getDefaultClassLoader();
        log(Log.INFO, TAG, pkg + " loaded, installing widget metadata hooks", null);

        if (systemServer) {
            systemClassLoader = cl;
            for (String className : SYSTEM_PM_CLASSES) {
                Class<?> clazz = findClass(cl, className);
                if (clazz == null) {
                    log(Log.DEBUG, TAG, "class not present: " + className, null);
                    continue;
                }
                for (String method : PM_METHODS) {
                    hookMethod(clazz, method);
                }
            }
        } else {
            Class<?> pmClass = resolvePackageManagerClass(cl);
            if (pmClass == null) {
                log(Log.WARN, TAG, "ApplicationPackageManager not found in " + pkg, null);
                return;
            }
            for (String method : PM_METHODS) {
                hookMethod(pmClass, method);
            }
        }

        log(Log.INFO, TAG, pkg + " hook installation finished", null);
    }

    private Class<?> findClass(ClassLoader cl, String name) {
        Class<?> found = loadClass(name, cl);
        if (found != null) {
            return found;
        }
        // system_server classes are not always visible from the module classloader;
        // try the other common classloaders before giving up.
        found = loadClass(name, Thread.currentThread().getContextClassLoader());
        if (found != null) {
            return found;
        }
        found = loadClass(name, ClassLoader.getSystemClassLoader());
        if (found != null) {
            return found;
        }
        return loadClass(name, null);
    }

    private Class<?> loadClass(String name, ClassLoader cl) {
        try {
            return Class.forName(name, false, cl);
        } catch (Throwable t) {
            return null;
        }
    }

    /**
     * ApplicationPackageManager is a hidden framework class; on some builds it may be
     * renamed. Fall back to the concrete class of the process PackageManager instance.
     */
    private Class<?> resolvePackageManagerClass(ClassLoader cl) {
        Class<?> clazz = findClass(cl, "android.app.ApplicationPackageManager");
        if (clazz != null) {
            return clazz;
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

            String id = "pm:" + pmClass.getSimpleName() + ":" + methodName
                    + "/" + method.getParameterCount();
            hook(method).setId(id).intercept(chain -> {
                Object result = chain.proceed();
                int widgets = patchResult(result);
                if (widgets > 0) {
                    log(Log.INFO, TAG, "query " + pmClass.getSimpleName() + "#" + methodName
                            + " uid=" + Binder.getCallingUid()
                            + " pid=" + Binder.getCallingPid()
                            + " target=" + String.valueOf(chain.getArg(0))
                            + " flags=" + number(chain.getArg(1))
                            + " widgets=" + widgets, null);
                }
                return result;
            });
            installed++;
            log(Log.INFO, TAG, "hooked " + pmClass.getSimpleName() + "#" + methodName
                    + "/" + method.getParameterCount(), null);
        }

        if (installed == 0) {
            log(Log.DEBUG, TAG, "target not found: " + pmClass.getSimpleName()
                    + "#" + methodName, null);
        }
    }

    private static boolean isTarget(String methodName, Method method) {
        Class<?>[] params = method.getParameterTypes();
        if (params.length == 0) {
            return false;
        }

        if ("getReceiverInfo".equals(methodName) || "getReceiverInfoAsUser".equals(methodName)
                || "getActivityInfo".equals(methodName)) {
            return method.getReturnType() == ActivityInfo.class
                    && params[0] == ComponentName.class;
        }
        if ("getPackageInfo".equals(methodName) || "getPackageInfoAsUser".equals(methodName)
                || "generatePackageInfo".equals(methodName)) {
            return method.getReturnType() == PackageInfo.class;
        }
        return false;
    }

    private int patchResult(Object result) {
        int widgets = 0;
        try {
            if (result instanceof ActivityInfo) {
                widgets += patchActivityInfo((ActivityInfo) result);
            } else if (result instanceof PackageInfo) {
                ActivityInfo[] receivers = ((PackageInfo) result).receivers;
                if (receivers != null) {
                    for (ActivityInfo info : receivers) {
                        widgets += patchActivityInfo(info);
                    }
                }
            }
        } catch (Throwable t) {
            log(Log.WARN, TAG, "failed to patch result", t);
        }
        return widgets;
    }

    private static long number(Object value) {
        return value instanceof Number ? ((Number) value).longValue() : -1L;
    }

    /**
     * Mark an app widget provider receiver as a MIUI widget; returns 1 if it is one.
     *
     * <p>Only providers that already have a widget instance placed on a host (home screen or
     * the assistant) are marked. Providers that are merely available in the picker stay
     * unmarked, which keeps third-party widgets visible in the home widget picker.
     */
    private int patchActivityInfo(ActivityInfo info) {
        if (info == null) {
            return 0;
        }

        Bundle metaData = info.metaData;
        if (metaData == null || !metaData.containsKey(KEY_WIDGET_PROVIDER)) {
            return 0;
        }
        if (metaData.getBoolean(KEY_MIUI_WIDGET, false)) {
            return 1;
        }

        try {
            ComponentName provider = new ComponentName(info.packageName, info.name);
            if (!hasBoundWidget(provider)) {
                return 1;
            }

            metaData.putBoolean(KEY_MIUI_WIDGET, true);

            String key = info.packageName + "/" + info.name;
            if (LOGGED.size() < 40 && LOGGED.add(key)) {
                log(Log.INFO, TAG, "marked bound widget provider: " + key, null);
            }
        } catch (Throwable t) {
            log(Log.WARN, TAG, "failed to mark " + info.packageName + "/" + info.name, t);
        }
        return 1;
    }

    /** True when this provider has at least one widget instance bound to a host. */
    private boolean hasBoundWidget(ComponentName provider) {
        if (Binder.getCallingUid() < APP_UID_START) {
            // system_server internal calls (e.g. AppWidgetService loading providers) are
            // not part of the picker or drag check; leave their metadata untouched.
            return false;
        }

        String key = provider.flattenToString();
        long now = SystemClock.elapsedRealtime();
        Long checkedAt = BOUND_CHECKED_AT.get(key);
        if (checkedAt != null && now - checkedAt < BOUND_CACHE_MS) {
            Boolean cached = BOUND_CACHE.get(key);
            return cached != null && cached;
        }

        boolean bound = false;
        try {
            Class<?> serviceManager = Class.forName("android.os.ServiceManager");
            IBinder binder = (IBinder) serviceManager
                    .getMethod("getService", String.class).invoke(null, "appwidget");
            Class<?> stub = Class.forName(
                    "com.android.internal.appwidget.IAppWidgetService$Stub",
                    false, systemClassLoader);
            Object service = stub.getMethod("asInterface", IBinder.class).invoke(null, binder);
            Method method = service.getClass().getMethod("getAppWidgetIds", ComponentName.class);
            int[] ids = (int[]) method.invoke(service, provider);
            bound = ids != null && ids.length > 0;
        } catch (Throwable t) {
            log(Log.DEBUG, TAG, "bound check failed for " + key, t);
        }

        BOUND_CACHE.put(key, bound);
        BOUND_CHECKED_AT.put(key, now);
        return bound;
    }
}
