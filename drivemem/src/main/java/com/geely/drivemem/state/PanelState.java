package com.geely.drivemem.state;

import android.content.Context;

import com.geely.drivemem.util.Prefs;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Bridge for context panels from Home Assistant (MQTT).
 *
 * MqttReporter writes the latest raw payload via {@link #set(String)};
 * ComfortActivity listens and renders it. Same-process static state allows
 * immediate updates without broadcasts.
 *
 * Dismissal is tracked here (not only in ComfortActivity) by panel identity
 * rather than exact payload hash:
 * - A live-updating panel (e.g. a ferry camera snapshot whose image URL query
 *   string, camera token, wait time or timestamp changes every minute) keeps
 *   the same {@link #dismissKey(String)} and stays dismissed across refreshes.
 * - Because {@link #set(String)} observes every incoming MQTT message even
 *   while ComfortActivity is paused, an explicit empty clear ("", "{}") or a
 *   genuinely different panel resets the dismissal cleanly.
 * - A {@code null} payload means no message has arrived from the broker yet
 *   (startup before connect) and never clears a persisted dismissal.
 */
public final class PanelState {
    public interface Listener {
        void onPanel(String json);
    }

    /** Persistence hook for the dismissed panel key (Prefs in production, fake in unit tests). */
    public interface Store {
        String load();
        void save(String key);
    }

    /** UI -> MQTT hook: notifies HA when the driver dismisses a panel. */
    public interface DismissSender {
        void sendDismissed(String panelId);
    }

    private static final int MAX_DISMISS_EVENT_LEN = 256;

    private static final Pattern PANEL_ID_ATTR = Pattern.compile(
            "\\bdata-panel-id\\s*=\\s*(?:\"([^\"]*)\"|'([^']*)'|([^\\s>]+))",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern PANEL_ID_COMMENT = Pattern.compile(
            "<!--\\s*panel-id\\s*:\\s*([^\\r\\n]+?)\\s*-->",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern H1_TAG = Pattern.compile(
            "<h1\\b[^>]*>(.*?)</h1>", Pattern.CASE_INSENSITIVE | Pattern.DOTALL);
    private static final Pattern H2_TAG = Pattern.compile(
            "<h2\\b[^>]*>(.*?)</h2>", Pattern.CASE_INSENSITIVE | Pattern.DOTALL);
    private static final Pattern IMG_TAG = Pattern.compile(
            "<img\\b[^>]*>", Pattern.CASE_INSENSITIVE);
    private static final Pattern SRC_ATTR = Pattern.compile(
            "\\bsrc\\s*=\\s*(?:\"([^\"]*)\"|'([^']*)'|([^\\s>]+))",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern BLOCK_NOISE = Pattern.compile(
            "<!--.*?-->|<style\\b[^>]*>.*?</style>|<script\\b[^>]*>.*?</script>",
            Pattern.CASE_INSENSITIVE | Pattern.DOTALL);
    private static final Pattern HTML_TAG = Pattern.compile("<[^>]*>");
    private static final Pattern DIGITS = Pattern.compile("\\d+");
    private static final Pattern WHITESPACE = Pattern.compile("\\s+");

    private static final Object LOCK = new Object();

    private static String current;
    private static Listener listener;
    private static String dismissedKey = "";
    private static Store store;
    private static DismissSender dismissSender;

    /** Loads the persisted dismissal key once at app startup (before MQTT connects). */
    public static void init(Context ctx) {
        if (ctx == null) {
            return;
        }
        final Context app = ctx.getApplicationContext();
        initStore(new Store() {
            @Override
            public String load() {
                return Prefs.getPanelDismissedKey(app);
            }

            @Override
            public void save(String key) {
                Prefs.setPanelDismissedKey(app, key);
            }
        });
    }

    /** Installs a custom persistence store and loads its saved dismissal key. */
    public static void initStore(Store s) {
        synchronized (LOCK) {
            store = s;
            String loaded = (s != null) ? s.load() : "";
            dismissedKey = (loaded == null) ? "" : loaded;
        }
    }

    /** Sets current panel payload (called by MqttReporter). Notifies listener. */
    public static void set(String payload) {
        Listener l;
        Store st = null;
        boolean clearPersisted = false;
        synchronized (LOCK) {
            current = payload;
            if (payload != null) {
                String key = dismissKey(payload);
                if (key.isEmpty() || (!dismissedKey.isEmpty() && !key.equals(dismissedKey))) {
                    if (!dismissedKey.isEmpty()) {
                        dismissedKey = "";
                        st = store;
                        clearPersisted = true;
                    }
                }
            }
            l = listener;
        }
        if (clearPersisted && st != null) {
            st.save("");
        }
        if (l != null) {
            l.onPanel(payload);
        }
    }

    public static String get() {
        synchronized (LOCK) {
            return current;
        }
    }

    public static void setListener(Listener l) {
        synchronized (LOCK) {
            listener = l;
        }
    }

    public static void setDismissSender(DismissSender s) {
        synchronized (LOCK) {
            dismissSender = s;
        }
    }

    public static void clearDismissSender(DismissSender s) {
        synchronized (LOCK) {
            if (dismissSender == s) {
                dismissSender = null;
            }
        }
    }

    /** Records that the driver dismissed this panel and notifies HA if connected. */
    public static void dismiss(String payload) {
        String key = dismissKey(payload);
        if (key.isEmpty()) {
            return;
        }
        Store st;
        DismissSender sender;
        synchronized (LOCK) {
            dismissedKey = key;
            st = store;
            sender = dismissSender;
        }
        if (st != null) {
            st.save(key);
        }
        if (sender != null) {
            sender.sendDismissed(dismissEventPayload(key));
        }
    }

    /** True when {@code payload} belongs to the currently dismissed panel. */
    public static boolean isDismissed(String payload) {
        String key = dismissKey(payload);
        if (key.isEmpty()) {
            return false;
        }
        synchronized (LOCK) {
            return key.equals(dismissedKey);
        }
    }

    /** Currently dismissed panel key, or {@code ""} when none is dismissed. */
    public static String dismissedKey() {
        synchronized (LOCK) {
            return dismissedKey;
        }
    }

    /** Clears all in-memory state (for unit tests). */
    public static void resetForTest() {
        synchronized (LOCK) {
            current = null;
            listener = null;
            dismissedKey = "";
            store = null;
            dismissSender = null;
        }
    }

    /**
     * Derives a stable identity key for a Home Assistant panel payload so live
     * refreshes of the same card (changing camera query tokens/timestamps,
     * base64 snapshot bytes, wait times, or "updated at" text) share one key,
     * while a different panel produces a different key.
     *
     * Priority:
     * 1. Explicit {@code data-panel-id="..."} or {@code <!-- panel-id: ... -->}.
     * 2. First {@code <h1>} (or {@code <h2>}) containing at least one letter,
     *    with digits normalized to {@code #}.
     * 3. Image source URLs (stripping {@code ?query}, {@code #fragment}, and
     *    digits in the path; collapsing {@code data:} URIs to {@code data}).
     * 4. Visible text with tags stripped and digits normalized to {@code #}.
     */
    public static String dismissKey(String payload) {
        if (payload == null) {
            return "";
        }
        String s = payload.trim();
        if (s.isEmpty() || "{}".equals(s)) {
            return "";
        }

        String explicitId = extractExplicitId(s);
        if (!explicitId.isEmpty()) {
            return "id:" + explicitId;
        }

        String heading = extractHeading(s);
        if (!heading.isEmpty()) {
            return "h:" + heading;
        }

        List<String> urls = extractImageSources(s);
        if (!urls.isEmpty()) {
            List<String> nonData = new ArrayList<>();
            for (String u : urls) {
                if (!"data".equals(u)) {
                    nonData.add(u);
                }
            }
            if (!nonData.isEmpty()) {
                return "img:" + joinComma(nonData);
            }
            String text = normalizeText(stripHtml(s));
            if (!text.isEmpty()) {
                return "img:data|txt:" + text;
            }
            return "img:data";
        }

        String text = normalizeText(stripHtml(s));
        if (!text.isEmpty()) {
            return "txt:" + text;
        }
        return "raw:" + s;
    }

    /** Public payload sent on {@code drivemem/<vin>/panel/dismissed}. */
    public static String dismissEventPayload(String key) {
        if (key == null || key.isEmpty()) {
            return "";
        }
        String out = key;
        if (out.startsWith("id:")) {
            out = out.substring(3);
        } else if (out.startsWith("h:")) {
            out = out.substring(2);
        } else if (out.startsWith("img:")) {
            out = out.substring(4);
        } else if (out.startsWith("txt:")) {
            out = out.substring(4);
        } else if (out.startsWith("raw:")) {
            out = out.substring(4);
        }
        if (out.length() > MAX_DISMISS_EVENT_LEN) {
            return out.substring(0, MAX_DISMISS_EVENT_LEN);
        }
        return out;
    }

    private static String extractExplicitId(String html) {
        Matcher attr = PANEL_ID_ATTR.matcher(html);
        if (attr.find()) {
            String val = firstGroup(attr);
            String cleaned = val.trim().toLowerCase(Locale.ROOT);
            if (!cleaned.isEmpty()) {
                return cleaned;
            }
        }
        Matcher comment = PANEL_ID_COMMENT.matcher(html);
        if (comment.find()) {
            String val = comment.group(1);
            if (val != null) {
                String cleaned = val.trim().toLowerCase(Locale.ROOT);
                if (!cleaned.isEmpty()) {
                    return cleaned;
                }
            }
        }
        return "";
    }

    private static String extractHeading(String html) {
        String h1 = matchHeading(H1_TAG, html);
        if (!h1.isEmpty()) {
            return h1;
        }
        return matchHeading(H2_TAG, html);
    }

    private static String matchHeading(Pattern pattern, String html) {
        Matcher m = pattern.matcher(html);
        if (!m.find()) {
            return "";
        }
        String text = normalizeText(stripHtml(m.group(1)));
        if (hasLetter(text)) {
            return text;
        }
        return "";
    }

    private static List<String> extractImageSources(String html) {
        List<String> result = new ArrayList<>();
        Matcher tagMatcher = IMG_TAG.matcher(html);
        while (tagMatcher.find()) {
            String tag = tagMatcher.group();
            Matcher srcMatcher = SRC_ATTR.matcher(tag);
            if (srcMatcher.find()) {
                String norm = normalizeImageSrc(firstGroup(srcMatcher));
                if (!norm.isEmpty() && !result.contains(norm)) {
                    result.add(norm);
                }
            }
        }
        return result;
    }

    private static String normalizeImageSrc(String raw) {
        if (raw == null) {
            return "";
        }
        String trimmed = raw.trim();
        if (trimmed.isEmpty()) {
            return "";
        }
        String lower = trimmed.toLowerCase(Locale.ROOT);
        if (lower.startsWith("data:")) {
            return "data";
        }
        int hash = lower.indexOf('#');
        if (hash >= 0) {
            lower = lower.substring(0, hash);
        }
        int query = lower.indexOf('?');
        if (query >= 0) {
            lower = lower.substring(0, query);
        }
        int schemeEnd = lower.indexOf("://");
        if (schemeEnd >= 0) {
            int pathStart = lower.indexOf('/', schemeEnd + 3);
            if (pathStart >= 0) {
                return lower.substring(0, pathStart)
                        + DIGITS.matcher(lower.substring(pathStart)).replaceAll("#");
            }
            return lower;
        }
        return DIGITS.matcher(lower).replaceAll("#");
    }

    private static String stripHtml(String html) {
        if (html == null || html.isEmpty()) {
            return "";
        }
        String cleaned = BLOCK_NOISE.matcher(html).replaceAll(" ");
        cleaned = HTML_TAG.matcher(cleaned).replaceAll(" ");
        return cleaned
                .replace("&nbsp;", " ")
                .replace("&amp;", "&")
                .replace("&lt;", "<")
                .replace("&gt;", ">")
                .replace("&quot;", "\"")
                .replace("&#39;", "'")
                .replace("&middot;", "·")
                .replace("&mdash;", "—")
                .replace("&ndash;", "–");
    }

    private static String normalizeText(String text) {
        if (text == null || text.isEmpty()) {
            return "";
        }
        String collapsed = WHITESPACE.matcher(text).replaceAll(" ").trim();
        if (collapsed.isEmpty()) {
            return "";
        }
        return DIGITS.matcher(collapsed.toLowerCase(Locale.ROOT)).replaceAll("#");
    }

    private static boolean hasLetter(String text) {
        for (int i = 0; i < text.length(); i++) {
            if (Character.isLetter(text.charAt(i))) {
                return true;
            }
        }
        return false;
    }

    private static String firstGroup(Matcher m) {
        for (int i = 1; i <= m.groupCount(); i++) {
            String g = m.group(i);
            if (g != null) {
                return g;
            }
        }
        return "";
    }

    private static String joinComma(List<String> items) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < items.size(); i++) {
            if (i > 0) {
                sb.append(',');
            }
            sb.append(items.get(i));
        }
        return sb.toString();
    }

    private PanelState() {}
}
