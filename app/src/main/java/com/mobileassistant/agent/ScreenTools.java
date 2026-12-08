package com.mobileassistant.agent;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.content.Context;
import android.graphics.Path;
import android.graphics.Rect;
import android.os.Build;
import android.os.Bundle;
import android.util.DisplayMetrics;
import android.view.accessibility.AccessibilityNodeInfo;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;
import java.io.File;

/** Screen reading and control of other apps through {@link ScreenService}. */
public class ScreenTools {

    /** Taps on elements whose label matches this need the user's approval. */
    private static final Pattern RISKY = Pattern.compile(
            "(?i)\\b(comprar|compra|pagar|pago|buy|pay|purchase|checkout|enviar|send|eliminar|borrar|delete|remove|"
                    + "desinstalar|uninstall|suscrib|subscribe|transferir|transfer|place order|realizar pedido|"
                    + "confirmar pedido|vaciar|empty trash|formatear|reset|restablecer)");

    public static final String NOT_ENABLED =
            "ERROR: screen control is not enabled. Tell the user to enable it: app menu ⋮ > 'Control de pantalla' "
                    + "(Settings > Accessibility > Mobile Assistant). Until then you can only open URLs/apps.";

    private final Context ctx;
    private final Tools.Confirmer confirmer;
    private final List<AccessibilityNodeInfo> lastNodes = new ArrayList<>();

    public ScreenTools(Context ctx, Tools.Confirmer confirmer) {
        this.ctx = ctx;
        this.confirmer = confirmer;
    }

    /** Returns an error if the app owning this window is not in the user's allow-list, else null. */
    private String guard(CharSequence pkgCs) {
        String pkg = pkgCs == null ? null : pkgCs.toString();
        if (pkg == null || Prefs.screenAppAllowed(ctx, pkg)) return null;
        String label = pkg;
        try {
            android.content.pm.PackageManager pm = ctx.getPackageManager();
            label = pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)) + " (" + pkg + ")";
        } catch (Exception ignored) {}
        return "BLOCKED: the app in front, " + label + ", is not authorized for screen control. "
                + "Allowed: " + Prefs.screenApps(ctx) + ". If the task needs it, call screen_control_settings "
                + "with action='allow_app' and app='" + pkg + "' (the user will be asked to approve).";
    }

    private static String label(AccessibilityNodeInfo n) {
        StringBuilder sb = new StringBuilder();
        if (n.getText() != null && n.getText().length() > 0) sb.append(n.getText());
        if (n.getContentDescription() != null && n.getContentDescription().length() > 0) {
            if (sb.length() > 0) sb.append(" / ");
            sb.append(n.getContentDescription());
        }
        if (sb.length() == 0 && Build.VERSION.SDK_INT >= 26 && n.getHintText() != null && n.getHintText().toString().trim().length() > 0) sb.append("hint: ").append(n.getHintText());
        return sb.toString().replace('\n', ' ');
    }

    /** Label of a node plus its direct children's text, so "Buy" inside a button container is caught. */
    private static String deepLabel(AccessibilityNodeInfo n) {
        StringBuilder sb = new StringBuilder(label(n));
        for (int i = 0; i < n.getChildCount() && i < 6; i++) {
            AccessibilityNodeInfo c = n.getChild(i);
            if (c != null) sb.append(' ').append(label(c));
        }
        return sb.toString().trim();
    }

    // ------------------------------------------------------------------ read

    /** Package of the app in front, or null. */
    public String foregroundPackage() {
        ScreenService s = ScreenService.get();
        AccessibilityNodeInfo root = s == null ? null : s.getRootInActiveWindow();
        return root == null || root.getPackageName() == null ? null : root.getPackageName().toString();
    }

    /** Brings an installed app to the front (keeps its current page/tab) and waits for it. */
    public String bringToFront(String pkg) throws Exception {
        if (pkg == null) return null;
        if (pkg.equals(foregroundPackage())) return null;
        android.content.Intent launch = ctx.getPackageManager().getLaunchIntentForPackage(pkg);
        if (launch == null) return "ERROR: cannot open " + pkg;
        launch.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK | android.content.Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
        ctx.startActivity(launch);
        for (int i = 0; i < 20 && !pkg.equals(foregroundPackage()); i++) Thread.sleep(250);
        Thread.sleep(1200);
        return null;
    }

    /**
     * Lists screen elements. Elements scrolled out of view are included and marked "offscreen"
     * (web pages keep them in the tree), so text below the fold can be found without scrolling.
     * With a filter only elements whose text contains it are listed.
     */
    public String read(int waitMs, String filter) throws Exception {
        ScreenService s = ScreenService.get();
        if (s == null) return NOT_ENABLED;
        if (waitMs > 0) Thread.sleep(Math.min(waitMs, 10000));
        AccessibilityNodeInfo root = s.getRootInActiveWindow();
        if (root == null) return "ERROR: could not read the screen (no active window). Try again after a short wait.";
        String blocked = guard(root.getPackageName());
        if (blocked != null) return blocked;
        lastNodes.clear();
        DisplayMetrics dm = ctx.getResources().getDisplayMetrics();
        StringBuilder sb = new StringBuilder("App in foreground: ").append(root.getPackageName())
                .append(" | screen ").append(dm.widthPixels).append('x').append(dm.heightPixels).append('\n')
                .append("Format: [index] (types) \"text / description\" id=… @centerX,centerY\n");
        String f = filter == null ? "" : filter.toLowerCase(Locale.ROOT).trim();
        walk(root, sb, f);
        if (lastNodes.isEmpty()) sb.append(f.isEmpty()
                ? "(no readable elements; the screen may be a canvas/image — use screen_capture to look at it)\n"
                : "(no element contains '" + filter + "')\n");
        return Tools.clip(sb.toString(), 16000);
    }

    private void walk(AccessibilityNodeInfo n, StringBuilder sb, String filter) {
        if (n == null || lastNodes.size() >= 400) return;
        String lbl = label(n);
        boolean visible = n.isVisibleToUser();
        boolean interesting = !lbl.isEmpty() || (visible && (n.isClickable() || n.isEditable() || n.isScrollable() || n.isCheckable()));
        if (interesting && !filter.isEmpty()) interesting = lbl.toLowerCase(Locale.ROOT).contains(filter);
        if (interesting) {
            Rect r = new Rect();
            n.getBoundsInScreen(r);
            int idx = lastNodes.size();
            lastNodes.add(n);
            sb.append('[').append(idx).append("] ");
            StringBuilder t = new StringBuilder();
            if (!visible) t.append("offscreen,");
            if (n.isClickable()) t.append("btn,");
            if (n.isEditable()) t.append("input,");
            if (n.isScrollable()) t.append("scroll,");
            if (n.isCheckable()) t.append(n.isChecked() ? "checked," : "unchecked,");
            if (n.isFocused()) t.append("focused,");
            if (t.length() > 0) sb.append('(').append(t.substring(0, t.length() - 1)).append(") ");
            if (!lbl.isEmpty()) sb.append('"').append(lbl.length() > 120 ? lbl.substring(0, 120) + "…" : lbl).append("\" ");
            String id = n.getViewIdResourceName();
            if (id != null) sb.append("id=").append(id.substring(id.indexOf('/') + 1)).append(' ');
            if (visible) sb.append('@').append(r.centerX()).append(',').append(r.centerY());
            sb.append('\n');
        }
        for (int i = 0; i < n.getChildCount(); i++) walk(n.getChild(i), sb, filter);
    }

    /** All text on the current screen (including offscreen web content), for pattern searches. */
    public String allText() {
        ScreenService s = ScreenService.get();
        AccessibilityNodeInfo root = s == null ? null : s.getRootInActiveWindow();
        if (root == null || guard(root.getPackageName()) != null) return "";
        StringBuilder sb = new StringBuilder();
        for (AccessibilityNodeInfo n : allNodes(root)) {
            String l = label(n);
            if (!l.isEmpty()) sb.append(l).append(" | ");
        }
        return sb.toString();
    }

    private List<AccessibilityNodeInfo> allNodes(AccessibilityNodeInfo root) {
        List<AccessibilityNodeInfo> out = new ArrayList<>();
        java.util.ArrayDeque<AccessibilityNodeInfo> q = new java.util.ArrayDeque<>();
        q.add(root);
        while (!q.isEmpty() && out.size() < 3000) {
            AccessibilityNodeInfo n = q.poll();
            out.add(n);
            for (int i = 0; i < n.getChildCount(); i++) { AccessibilityNodeInfo c = n.getChild(i); if (c != null) q.add(c); }
        }
        return out;
    }

    /**
     * Takes a temporary screenshot (Android 11+) of the authorized app in front and returns a JPEG file
     * in the cache. The caller must delete it after use.
     */
    public File screenshot() throws Exception {
        ScreenService s = ScreenService.get();
        if (s == null) throw new Exception(NOT_ENABLED);
        if (Build.VERSION.SDK_INT < 30) throw new Exception("Screenshots need Android 11 or newer.");
        AccessibilityNodeInfo root = s.getRootInActiveWindow();
        String blocked = root == null ? null : guard(root.getPackageName());
        if (blocked != null) throw new Exception(blocked);
        CountDownLatch latch = new CountDownLatch(1);
        android.graphics.Bitmap[] out = {null};
        String[] err = {null};
        s.takeScreenshot(android.view.Display.DEFAULT_DISPLAY, ctx.getMainExecutor(),
                new AccessibilityService.TakeScreenshotCallback() {
                    @Override public void onSuccess(AccessibilityService.ScreenshotResult r) {
                        try {
                            android.hardware.HardwareBuffer hb = r.getHardwareBuffer();
                            android.graphics.Bitmap hw = android.graphics.Bitmap.wrapHardwareBuffer(hb, r.getColorSpace());
                            out[0] = hw == null ? null : hw.copy(android.graphics.Bitmap.Config.ARGB_8888, false);
                            hb.close();
                        } catch (Exception e) { err[0] = e.toString(); }
                        latch.countDown();
                    }
                    @Override public void onFailure(int code) { err[0] = "error code " + code; latch.countDown(); }
                });
        latch.await(10, TimeUnit.SECONDS);
        if (out[0] == null) throw new Exception("Screenshot failed: " + (err[0] == null ? "timeout" : err[0]));
        android.graphics.Bitmap bmp = out[0];
        int max = Math.max(bmp.getWidth(), bmp.getHeight());
        if (max > 1600) {
            float k = 1600f / max;
            bmp = android.graphics.Bitmap.createScaledBitmap(bmp, Math.round(bmp.getWidth() * k), Math.round(bmp.getHeight() * k), true);
        }
        File dir = new File(ctx.getCacheDir(), "screens");
        dir.mkdirs();
        File f = new File(dir, "shot_" + System.currentTimeMillis() + ".jpg");
        try (java.io.FileOutputStream os = new java.io.FileOutputStream(f)) {
            bmp.compress(android.graphics.Bitmap.CompressFormat.JPEG, 85, os);
        }
        return f;
    }

    // ------------------------------------------------------------------ find

    private List<AccessibilityNodeInfo> all(AccessibilityNodeInfo root) {
        List<AccessibilityNodeInfo> out = new ArrayList<>();
        collect(root, out);
        return out;
    }

    private void collect(AccessibilityNodeInfo n, List<AccessibilityNodeInfo> out) {
        if (n == null || out.size() > 2000) return;
        if (n.isVisibleToUser()) out.add(n);
        for (int i = 0; i < n.getChildCount(); i++) collect(n.getChild(i), out);
    }

    private AccessibilityNodeInfo findByText(AccessibilityNodeInfo root, String text) {
        String q = text.toLowerCase(Locale.ROOT).trim();
        AccessibilityNodeInfo contains = null;
        for (AccessibilityNodeInfo n : all(root)) {
            String l = label(n).toLowerCase(Locale.ROOT);
            if (l.isEmpty()) continue;
            if (l.equals(q) || (n.getText() != null && n.getText().toString().equalsIgnoreCase(q))
                    || (n.getContentDescription() != null && n.getContentDescription().toString().equalsIgnoreCase(q))) return n;
            if (contains == null && l.contains(q)) contains = n;
        }
        return contains;
    }

    private AccessibilityNodeInfo nodeAt(AccessibilityNodeInfo root, int x, int y) {
        AccessibilityNodeInfo best = null;
        long bestArea = Long.MAX_VALUE;
        Rect r = new Rect();
        for (AccessibilityNodeInfo n : all(root)) {
            n.getBoundsInScreen(r);
            if (r.contains(x, y)) {
                long area = (long) r.width() * r.height();
                if (area < bestArea && !deepLabel(n).isEmpty()) { best = n; bestArea = area; }
            }
        }
        return best;
    }

    // ------------------------------------------------------------------ actions

    private boolean gestureTap(int x, int y) throws InterruptedException {
        Path p = new Path();
        p.moveTo(x, y);
        return gesture(new GestureDescription.StrokeDescription(p, 0, 60));
    }

    private boolean gesture(GestureDescription.StrokeDescription stroke) throws InterruptedException {
        ScreenService s = ScreenService.get();
        if (s == null) return false;
        CountDownLatch l = new CountDownLatch(1);
        boolean[] ok = {false};
        boolean dispatched = s.dispatchGesture(new GestureDescription.Builder().addStroke(stroke).build(),
                new AccessibilityService.GestureResultCallback() {
                    @Override public void onCompleted(GestureDescription g) { ok[0] = true; l.countDown(); }
                    @Override public void onCancelled(GestureDescription g) { l.countDown(); }
                }, null);
        if (!dispatched) return false;
        l.await(5, TimeUnit.SECONDS);
        return ok[0];
    }

    private boolean approveIfRisky(String what) {
        if (!RISKY.matcher(what).find()) return true;
        return confirmer.confirm("⚠️ Tocar un botón sensible",
                "El asistente quiere tocar:\n\n\"" + what + "\"\n\nEsto podría comprar, pagar, enviar o borrar algo.");
    }

    /** Tap by index from the last screen_read, by visible text, or by coordinates. */
    public String tap(int index, String text, int x, int y) throws Exception {
        ScreenService s = ScreenService.get();
        if (s == null) return NOT_ENABLED;
        AccessibilityNodeInfo node = null;
        if (index >= 0) {
            if (index >= lastNodes.size()) return "ERROR: index " + index + " not in the last screen_read (call screen_read again)";
            node = lastNodes.get(index);
            node.refresh();
            String blocked = guard(node.getPackageName());
            if (blocked != null) return blocked;
        } else if (text != null && !text.isEmpty()) {
            AccessibilityNodeInfo root = s.getRootInActiveWindow();
            if (root == null) return "ERROR: no active window";
            String blocked = guard(root.getPackageName());
            if (blocked != null) return blocked;
            node = findByText(root, text);
            if (node == null) return "ERROR: no element with text '" + text + "' on screen (use screen_read)";
        } else if (x >= 0 && y >= 0) {
            AccessibilityNodeInfo root = s.getRootInActiveWindow();
            if (root == null) return "ERROR: no active window";
            String blocked = guard(root.getPackageName());
            if (blocked != null) return blocked;
            AccessibilityNodeInfo under = nodeAt(root, x, y);
            String what = under == null ? "" : deepLabel(under);
            if (!approveIfRisky(what)) return "DENIED by the user.";
            boolean ok = gestureTap(x, y);
            return (ok ? "Tapped at " : "FAILED to tap at ") + x + "," + y + (what.isEmpty() ? "" : " (on \"" + what + "\")");
        } else {
            return "ERROR: give index, text or x,y";
        }
        String what = deepLabel(node);
        if (!approveIfRisky(what)) return "DENIED by the user.";
        AccessibilityNodeInfo clickable = node;
        while (clickable != null && !clickable.isClickable()) clickable = clickable.getParent();
        if (clickable != null && clickable.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
            return "Clicked \"" + what + "\"";
        }
        Rect r = new Rect();
        node.getBoundsInScreen(r);
        boolean ok = gestureTap(r.centerX(), r.centerY());
        return (ok ? "Tapped \"" : "FAILED to tap \"") + what + "\" at " + r.centerX() + "," + r.centerY();
    }

    public String type(String text, String target, boolean submit) throws Exception {
        ScreenService s = ScreenService.get();
        if (s == null) return NOT_ENABLED;
        AccessibilityNodeInfo root = s.getRootInActiveWindow();
        if (root == null) return "ERROR: no active window";
        String blocked = guard(root.getPackageName());
        if (blocked != null) return blocked;
        AccessibilityNodeInfo field = null;
        if (target != null && !target.isEmpty()) {
            String q = target.toLowerCase(Locale.ROOT);
            for (AccessibilityNodeInfo n : all(root)) {
                if (!n.isEditable()) continue;
                String id = String.valueOf(n.getViewIdResourceName()).toLowerCase(Locale.ROOT);
                if (label(n).toLowerCase(Locale.ROOT).contains(q) || id.contains(q)) { field = n; break; }
            }
        }
        if (field == null) {
            AccessibilityNodeInfo f = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT);
            if (f != null && f.isEditable()) field = f;
        }
        if (field == null) for (AccessibilityNodeInfo n : all(root)) if (n.isEditable()) { field = n; break; }
        if (field == null) return "ERROR: no text field on screen. Tap the search box/field first, then screen_type.";
        field.performAction(AccessibilityNodeInfo.ACTION_FOCUS);
        field.performAction(AccessibilityNodeInfo.ACTION_CLICK);
        Bundle b = new Bundle();
        b.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text);
        boolean ok = field.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, b);
        String res = (ok ? "Typed into " : "FAILED to type into ") + "field \"" + label(field) + "\"";
        if (submit) {
            boolean sent = false;
            if (Build.VERSION.SDK_INT >= 30) {
                sent = field.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.getId());
            }
            res += sent ? " and pressed Enter" : " (Enter not supported here: tap the search/send button instead)";
        }
        return res;
    }

    public String swipe(String scroll) throws Exception {
        ScreenService svc = ScreenService.get();
        if (svc == null) return NOT_ENABLED;
        AccessibilityNodeInfo root = svc.getRootInActiveWindow();
        String blocked = root == null ? null : guard(root.getPackageName());
        if (blocked != null) return blocked;
        DisplayMetrics dm = ctx.getResources().getDisplayMetrics();
        int w = dm.widthPixels, h = dm.heightPixels;
        int x1 = w / 2, y1 = h / 2, x2 = x1, y2 = y1;
        switch (scroll == null ? "down" : scroll.toLowerCase(Locale.ROOT)) {
            case "down": y1 = h * 3 / 4; y2 = h / 4; break;   // content moves up, shows what is below
            case "up": y1 = h / 4; y2 = h * 3 / 4; break;
            case "right": x1 = w * 4 / 5; x2 = w / 5; break;
            case "left": x1 = w / 5; x2 = w * 4 / 5; break;
            default: return "ERROR: scroll must be down, up, left or right";
        }
        Path p = new Path();
        p.moveTo(x1, y1);
        p.lineTo(x2, y2);
        boolean ok = gesture(new GestureDescription.StrokeDescription(p, 0, 350));
        return ok ? "Scrolled " + scroll : "FAILED to scroll";
    }

    public String key(String key) {
        ScreenService s = ScreenService.get();
        if (s == null) return NOT_ENABLED;
        int a;
        switch (key.toLowerCase(Locale.ROOT)) {
            case "back": a = AccessibilityService.GLOBAL_ACTION_BACK; break;
            case "home": a = AccessibilityService.GLOBAL_ACTION_HOME; break;
            case "recents": a = AccessibilityService.GLOBAL_ACTION_RECENTS; break;
            case "notifications": a = AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS; break;
            case "quick_settings": a = AccessibilityService.GLOBAL_ACTION_QUICK_SETTINGS; break;
            case "lock_screen": a = AccessibilityService.GLOBAL_ACTION_LOCK_SCREEN; break;
            case "screenshot": a = AccessibilityService.GLOBAL_ACTION_TAKE_SCREENSHOT; break;
            default: return "ERROR: unknown key. Use back, home, recents, notifications, quick_settings, lock_screen, screenshot";
        }
        return s.performGlobalAction(a) ? "Pressed " + key : "FAILED to press " + key;
    }
}
