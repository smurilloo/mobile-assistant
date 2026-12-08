package com.mobileassistant.agent;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.provider.Settings;
import android.text.InputType;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.Menu;
import android.view.MenuItem;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import android.app.ProgressDialog;
import android.text.Html;

import java.io.File;
import java.util.concurrent.CountDownLatch;

public class MainActivity extends Activity implements Tools.Confirmer {

    private static final int BG = Color.parseColor("#111827");
    private static final int USER_BG = Color.parseColor("#D97757");
    private static final int BOT_BG = Color.parseColor("#1F2937");
    private static final int TOOL_BG = Color.parseColor("#0B1220");
    private static final int TEXT = Color.parseColor("#F3F4F6");
    private static final int MUTED = Color.parseColor("#9CA3AF");

    private LinearLayout list;
    private ScrollView scroll;
    private EditText input;
    private Button send;
    private TextView status;
    private Agent agent;
    private volatile boolean busy;
    private volatile AlertDialog pendingDialog;
    private volatile CountDownLatch pendingLatch;
    private volatile boolean resumed;
    private static boolean updateChecked;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        Prefs.migrate(this);
        // Re-enables screen control automatically (e.g. after an update) if WRITE_SECURE_SETTINGS was granted.
        if (ScreenService.get() == null) ScreenService.enableWithSecureSettings(this);
        agent = new Agent(this, this);
        buildUi();
        addInfo("Hola 👋 Soy tu asistente. Puedo ejecutar comandos en el teléfono, manejar archivos, buscar en la web y abrir apps.\n"
                + "Nunca borraré ni sobrescribiré nada sin pedirte permiso.");
        maybeAskStorage();
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != 0)
            requestPermissions(new String[]{android.Manifest.permission.POST_NOTIFICATIONS}, 2);
        if (!updateChecked) { updateChecked = true; checkUpdate(true); }
    }

    @Override
    protected void onPause() {
        resumed = false;
        super.onPause();
    }

    @Override
    protected void onResume() {
        super.onResume();
        resumed = true;
        AgentService.cancelConfirm(this);
        if (!busy) updateStatus();
    }

    private int dp(int v) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics());
    }

    private void buildUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(BG);

        status = new TextView(this);
        status.setTextColor(MUTED);
        status.setTextSize(12);
        status.setPadding(dp(12), dp(6), dp(12), dp(6));
        status.setOnClickListener(v -> startActivity(new Intent(this, SettingsActivity.class)));
        root.addView(status);

        scroll = new ScrollView(this);
        list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        list.setPadding(dp(8), dp(4), dp(8), dp(8));
        scroll.addView(list);
        root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1f));

        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setPadding(dp(8), dp(6), dp(8), dp(8));
        bar.setGravity(Gravity.BOTTOM);

        input = new EditText(this);
        input.setHint("Pídeme una tarea…");
        input.setHintTextColor(MUTED);
        input.setTextColor(TEXT);
        input.setMaxLines(6);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        GradientDrawable ib = new GradientDrawable();
        ib.setColor(BOT_BG);
        ib.setCornerRadius(dp(20));
        input.setBackground(ib);
        input.setPadding(dp(14), dp(10), dp(14), dp(10));
        bar.addView(input, new LinearLayout.LayoutParams(0, -2, 1f));

        send = new Button(this);
        send.setText("Enviar");
        send.setAllCaps(false);
        LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(-2, -2);
        sp.leftMargin = dp(6);
        bar.addView(send, sp);
        send.setOnClickListener(v -> {
            if (busy) stop(); else submit();
        });
        root.addView(bar);

        setContentView(root);
        getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
    }

    private void updateStatus() {
        String pid = Prefs.provider(this);
        status.setText("⚙ " + Providers.get(pid).name + " · " + Prefs.model(this, pid) + "   (toca para cambiar)");
    }

    // ------------------------------------------------------------------ chat bubbles

    private TextView bubble(String text, int bg, int color, boolean right, boolean mono) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextColor(color);
        tv.setTextSize(mono ? 12 : 15);
        tv.setTextIsSelectable(true);
        if (mono) tv.setTypeface(Typeface.MONOSPACE);
        tv.setPadding(dp(12), dp(8), dp(12), dp(8));
        GradientDrawable d = new GradientDrawable();
        d.setColor(bg);
        d.setCornerRadius(dp(14));
        tv.setBackground(d);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
        lp.topMargin = dp(6);
        lp.gravity = right ? Gravity.END : Gravity.START;
        if (right) lp.leftMargin = dp(40); else lp.rightMargin = dp(right ? 0 : 24);
        tv.setLayoutParams(lp);
        tv.setOnLongClickListener(v -> {
            ClipboardManager cm = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
            cm.setPrimaryClip(ClipData.newPlainText("msg", tv.getText()));
            Toast.makeText(this, "Copiado", Toast.LENGTH_SHORT).show();
            return true;
        });
        list.addView(tv);
        scroll.post(() -> scroll.fullScroll(View.FOCUS_DOWN));
        return tv;
    }

    private void addInfo(String t) { bubble(t, BOT_BG, MUTED, false, false); }

    /** Assistant text with simple Markdown (**bold**, `code`) rendered. */
    private void addAssistant(String t) {
        TextView tv = bubble(t, BOT_BG, TEXT, false, false);
        String h = Html.escapeHtml(t)
                .replaceAll("\\*\\*(.+?)\\*\\*", "<b>$1</b>")
                .replaceAll("`([^`]+)`", "<tt>$1</tt>")
                .replace("\n", "<br>");
        tv.setText(Html.fromHtml(h, Html.FROM_HTML_MODE_COMPACT));
    }

    private void addTool(String header, String body) {
        String shortBody = body.length() > 700 ? body.substring(0, 700) + "\n… (toca para ver todo)" : body;
        TextView tv = bubble(header + "\n" + shortBody, TOOL_BG, Color.parseColor("#A7F3D0"), false, true);
        if (body.length() > 700) {
            final boolean[] expanded = {false};
            tv.setOnClickListener(v -> {
                expanded[0] = !expanded[0];
                tv.setText(header + "\n" + (expanded[0] ? body : shortBody));
            });
        }
    }

    // ------------------------------------------------------------------ agent

    private void submit() {
        String text = input.getText().toString().trim();
        if (text.isEmpty()) return;
        input.setText("");
        bubble(text, USER_BG, Color.WHITE, true, false);
        setBusy(true);
        new Thread(() -> agent.run(text, new Agent.Listener() {
            @Override public void onAssistantText(String t) { runOnUiThread(() -> addAssistant(t)); }
            @Override public void onToolCall(String name, String args) {
                runOnUiThread(() -> addTool("▶ " + name, args.replace("\\/", "/")));
            }
            @Override public void onToolResult(String name, String result) {
                runOnUiThread(() -> addTool("◀ " + name, result));
            }
            @Override public void onError(String m) {
                runOnUiThread(() -> bubble("⚠ " + m, Color.parseColor("#7F1D1D"), TEXT, false, false));
            }
            @Override public void onFinished() { runOnUiThread(() -> setBusy(false)); }
        }), "agent").start();
    }

    private void stop() {
        agent.cancel();
        CountDownLatch l = pendingLatch;
        if (l != null) l.countDown();
        AlertDialog d = pendingDialog;
        if (d != null) d.dismiss();
    }

    private void setBusy(boolean b) {
        busy = b;
        if (b) AgentService.start(this); else AgentService.stop(this);
        send.setText(b ? "Detener" : "Enviar");
        status.setText(b ? "⏳ Trabajando…" : "");
        if (!b) updateStatus();
    }

    /** Called from the agent thread; shows a dialog and waits for the user's decision. */
    @Override
    public boolean confirm(String title, String detail) {
        final CountDownLatch latch = new CountDownLatch(1);
        final boolean[] allowed = {false};
        pendingLatch = latch;
        runOnUiThread(() -> {
            TextView msg = new TextView(this);
            msg.setText(detail);
            msg.setTextIsSelectable(true);
            msg.setTypeface(Typeface.MONOSPACE);
            msg.setPadding(dp(20), dp(12), dp(20), dp(4));
            ScrollView sv = new ScrollView(this);
            sv.addView(msg);
            pendingDialog = new AlertDialog.Builder(this)
                    .setTitle(title)
                    .setView(sv)
                    .setCancelable(false)
                    .setPositiveButton("Permitir", (d, w) -> { allowed[0] = true; latch.countDown(); })
                    .setNegativeButton("Denegar", (d, w) -> latch.countDown())
                    .show();
        });
        if (!resumed) AgentService.notifyConfirm(this, title);
        try {
            latch.await();
        } catch (InterruptedException e) {
            return false;
        } finally {
            pendingLatch = null;
            pendingDialog = null;
        }
        final boolean ok = allowed[0];
        runOnUiThread(() -> addInfo(ok ? "✅ Permitido: " + title : "🚫 Denegado: " + title));
        return ok;
    }

    // ------------------------------------------------------------------ storage permission

    private boolean hasAllFiles() {
        return Build.VERSION.SDK_INT < Build.VERSION_CODES.R || Environment.isExternalStorageManager();
    }

    private void maybeAskStorage() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            if (!hasAllFiles()) {
                new AlertDialog.Builder(this)
                        .setTitle("Acceso a archivos")
                        .setMessage("Para que el asistente pueda leer y gestionar archivos de tu almacenamiento (/sdcard), "
                                + "activa \"Permitir acceso para administrar todos los archivos\".\n\n"
                                + "Aun así, cualquier borrado o sobrescritura te pedirá confirmación.")
                        .setPositiveButton("Abrir ajustes", (d, w) -> openAllFilesSettings())
                        .setNegativeButton("Ahora no", null)
                        .show();
            }
        } else if (checkSelfPermission(android.Manifest.permission.READ_EXTERNAL_STORAGE) != 0) {
            requestPermissions(new String[]{android.Manifest.permission.READ_EXTERNAL_STORAGE,
                    android.Manifest.permission.WRITE_EXTERNAL_STORAGE}, 1);
        }
    }

    private void openAllFilesSettings() {
        try {
            startActivity(new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                    Uri.parse("package:" + getPackageName())));
        } catch (Exception e) {
            startActivity(new Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION));
        }
    }

    // ------------------------------------------------------------------ menu

    @Override
    public boolean onCreateOptionsMenu(Menu menu) {
        menu.add(0, 1, 0, "Nueva conversación");
        menu.add(0, 2, 0, "Ajustes / proveedor LLM");
        menu.add(0, 3, 0, "Permiso de archivos");
        menu.add(0, 4, 0, "Control de pantalla (tocar/escribir en apps)");
        menu.add(0, 5, 0, "Buscar actualización (v" + BuildConfig.VERSION_NAME + ")");
        return true;
    }

    @Override
    public boolean onOptionsItemSelected(MenuItem item) {
        switch (item.getItemId()) {
            case 1:
                if (busy) stop();
                agent.reset();
                list.removeAllViews();
                addInfo("Nueva conversación.");
                return true;
            case 2:
                startActivity(new Intent(this, SettingsActivity.class));
                return true;
            case 3:
                if (hasAllFiles()) Toast.makeText(this, "Ya tienes acceso a todos los archivos", Toast.LENGTH_SHORT).show();
                else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) openAllFilesSettings();
                else maybeAskStorage();
                return true;
            case 4:
                showScreenControlHelp();
                return true;
            case 5:
                checkUpdate(false);
                return true;
        }
        return super.onOptionsItemSelected(item);
    }

    // ------------------------------------------------------------------ screen control

    private void showScreenControlHelp() {
        boolean on = ScreenService.get() != null;
        new AlertDialog.Builder(this)
                .setTitle("Control de pantalla " + (on ? "✅ activo" : "⛔ inactivo"))
                .setMessage("Permite que el asistente lea la pantalla y toque, escriba o deslice en otras apps "
                        + "(por ejemplo, darle play a un video en Brave). Comprar, pagar, enviar o borrar siempre te pide confirmación.\n\n"
                        + "Para activarlo: Ajustes > Accesibilidad > Apps descargadas / Servicios instalados > "
                        + "\"Mobile Assistant: control de pantalla\" > Activar.\n\n"
                        + "Si aparece \"Ajuste restringido\": ve a Ajustes > Apps > Mobile Assistant > menú ⋮ (arriba a la derecha) > "
                        + "\"Permitir ajustes restringidos\", y vuelve a intentarlo.")
                .setPositiveButton("Abrir Accesibilidad", (d, w) ->
                        startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)))
                .setNeutralButton("Info de la app", (d, w) ->
                        startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + getPackageName()))))
                .setNegativeButton("Cerrar", null)
                .show();
    }

    // ------------------------------------------------------------------ self-update

    private void checkUpdate(boolean silent) {
        if (!silent) Toast.makeText(this, "Buscando actualización…", Toast.LENGTH_SHORT).show();
        new Thread(() -> {
            try {
                Updater.Release r = Updater.latest();
                boolean newer = Updater.isNewer(r.tag, BuildConfig.VERSION_NAME);
                runOnUiThread(() -> {
                    if (isFinishing()) return;
                    if (!newer) {
                        if (!silent) new AlertDialog.Builder(this).setTitle("Estás al día")
                                .setMessage("Tienes la última versión (v" + BuildConfig.VERSION_NAME + ").")
                                .setPositiveButton("OK", null).show();
                        return;
                    }
                    new AlertDialog.Builder(this)
                            .setTitle("Nueva versión " + r.tag)
                            .setMessage("Tienes v" + BuildConfig.VERSION_NAME + ".\n\n" + (r.notes.isEmpty() ? "" : r.notes + "\n\n")
                                    + "Tu configuración y API keys se conservan.")
                            .setPositiveButton("Actualizar", (d, w) -> downloadAndInstall(r))
                            .setNegativeButton("Luego", null)
                            .show();
                });
            } catch (Exception e) {
                if (!silent) runOnUiThread(() -> Toast.makeText(this, "No se pudo buscar: " + e.getMessage(), Toast.LENGTH_LONG).show());
            }
        }).start();
    }

    @SuppressWarnings("deprecation")
    private void downloadAndInstall(Updater.Release r) {
        if (!getPackageManager().canRequestPackageInstalls()) {
            new AlertDialog.Builder(this)
                    .setTitle("Permiso necesario")
                    .setMessage("Activa \"Permitir de esta fuente\" para que Mobile Assistant pueda instalar su actualización. "
                            + "Luego vuelve y toca de nuevo \"Buscar actualización\".")
                    .setPositiveButton("Abrir ajustes", (d, w) -> startActivity(new Intent(
                            Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + getPackageName()))))
                    .show();
            return;
        }
        ProgressDialog pd = new ProgressDialog(this);
        pd.setTitle("Descargando " + r.tag);
        pd.setProgressStyle(ProgressDialog.STYLE_HORIZONTAL);
        pd.setMax(100);
        pd.setCancelable(false);
        pd.show();
        new Thread(() -> {
            try {
                File apk = Updater.download(this, r, (done, total) -> {
                    if (total > 0) runOnUiThread(() -> pd.setProgress((int) (done * 100 / total)));
                });
                runOnUiThread(pd::dismiss);
                Updater.install(this, apk);
            } catch (Exception e) {
                runOnUiThread(() -> {
                    pd.dismiss();
                    Toast.makeText(this, "Error al actualizar: " + e.getMessage(), Toast.LENGTH_LONG).show();
                });
            }
        }).start();
    }
}
