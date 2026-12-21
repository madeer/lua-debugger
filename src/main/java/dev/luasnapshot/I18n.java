package dev.luasnapshot;

import com.intellij.DynamicBundle;
import com.intellij.ide.util.PropertiesComponent;
import com.intellij.openapi.application.ApplicationManager;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.text.MessageFormat;
import java.util.*;
import java.util.concurrent.CopyOnWriteArrayList;

/** 全插件双语资源管理（默认 English，支持 EN / 中文 / Auto 跟随 IDE 热切换）。 */
final class I18n {
    private static final String PREF_KEY = "dev.luasnapshot.lang.v1";

    enum Lang {
        EN("en"),
        ZH("zh"),
        AUTO("auto");

        final String id;
        Lang(String id) { this.id = id; }

        static Lang fromId(String id) {
            if ("zh".equalsIgnoreCase(id)) return ZH;
            if ("auto".equalsIgnoreCase(id)) return AUTO;
            return EN;
        }
    }

    private static final Properties EN_BUNDLE = load("/messages/LuaDebugger_en.properties");
    private static final Properties ZH_BUNDLE = load("/messages/LuaDebugger_zh_CN.properties");
    private static final List<Runnable> LISTENERS = new CopyOnWriteArrayList<>();
    private static volatile Lang fallbackPref = Lang.EN;

    private I18n() {}

    private static Properties load(String path) {
        Properties props = new Properties();
        try (InputStream in = I18n.class.getResourceAsStream(path)) {
            if (in != null) {
                try (Reader reader = new InputStreamReader(in, StandardCharsets.UTF_8)) {
                    props.load(reader);
                }
            }
        } catch (IOException ignored) {}
        return props;
    }

    static Lang preference() {
        try {
            if (ApplicationManager.getApplication() != null) {
                String val = PropertiesComponent.getInstance().getValue(PREF_KEY, Lang.EN.id);
                return Lang.fromId(val);
            }
        } catch (Throwable ignored) {}
        return fallbackPref;
    }

    static void setPreference(Lang lang) {
        Lang next = lang == null ? Lang.EN : lang;
        fallbackPref = next;
        try {
            if (ApplicationManager.getApplication() != null) {
                PropertiesComponent.getInstance().setValue(PREF_KEY, next.id);
            }
        } catch (Throwable ignored) {}
        for (Runnable listener : LISTENERS) {
            try { listener.run(); } catch (Throwable ignored) {}
        }
    }

    static boolean isChinese() {
        Lang pref = preference();
        if (pref == Lang.ZH) return true;
        if (pref == Lang.EN) return false;
        Locale locale = detectIdeLocale();
        return locale != null && "zh".equalsIgnoreCase(locale.getLanguage());
    }

    private static Locale detectIdeLocale() {
        try {
            if (ApplicationManager.getApplication() != null) {
                Locale ide = DynamicBundle.getLocale();
                if (ide != null) return ide;
            }
        } catch (Throwable ignored) {}
        return Locale.getDefault();
    }

    static String t(String key, Object... args) {
        Properties active = isChinese() ? ZH_BUNDLE : EN_BUNDLE;
        String pattern = active.getProperty(key);
        if (pattern == null) pattern = EN_BUNDLE.getProperty(key, key);
        if (args == null || args.length == 0) return pattern;
        return MessageFormat.format(pattern.replace("'", "''"), args);
    }

    static void addListener(Runnable listener) {
        LISTENERS.add(listener);
    }

    static void removeListener(Runnable listener) {
        LISTENERS.remove(listener);
    }

    static Set<String> englishKeys() { return EN_BUNDLE.stringPropertyNames(); }
    static Set<String> chineseKeys() { return ZH_BUNDLE.stringPropertyNames(); }
}
