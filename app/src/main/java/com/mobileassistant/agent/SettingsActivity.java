package com.mobileassistant.agent;

import android.app.Activity;
import android.app.AlertDialog;
import android.graphics.Color;
import android.os.Bundle;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.util.TypedValue;
import android.view.View;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Choose the active LLM provider and set the API key / model / base URL of each provider. */
public class SettingsActivity extends Activity {

    private static final int TEXT = Color.parseColor("#F3F4F6");
    private static final int MUTED = Color.parseColor("#9CA3AF");

    private Spinner spinner;
    private EditText keyEt, modelEt, urlEt, stepsEt, visionEt;
    private CheckBox showKey, confirmAll;
    private String shownId;

    private int dp(int v) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics());
    }

    private TextView label(LinearLayout parent, String text) {
        TextView t = new TextView(this);
        t.setText(text);
        t.setTextColor(MUTED);
        t.setTextSize(13);
        t.setPadding(0, dp(14), 0, dp(2));
        parent.addView(t);
        return t;
    }

    private EditText field(LinearLayout parent, String hint) {
        EditText e = new EditText(this);
        e.setHint(hint);
        e.setTextColor(TEXT);
        e.setHintTextColor(Color.parseColor("#6B7280"));
        e.setSingleLine(true);
        parent.addView(e, new LinearLayout.LayoutParams(-1, -2));
        return e;
    }

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        ScrollView sv = new ScrollView(this);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(16), dp(8), dp(16), dp(24));
        sv.addView(root);

        label(root, "Proveedor activo");
        spinner = new Spinner(this);
        ArrayAdapter<Providers.P> ad = new ArrayAdapter<>(this, android.R.layout.simple_spinner_item, Providers.ALL);
        ad.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        spinner.setAdapter(ad);
        root.addView(spinner);

        label(root, "API key (se guarda por proveedor, solo en este teléfono)");
        keyEt = field(root, "sk-…");
        keyEt.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        showKey = new CheckBox(this);
        showKey.setText("Mostrar key");
        showKey.setTextColor(MUTED);
        showKey.setOnCheckedChangeListener((v, c) -> keyEt.setInputType(InputType.TYPE_CLASS_TEXT
                | (c ? InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD : InputType.TYPE_TEXT_VARIATION_PASSWORD)));
        root.addView(showKey);

        label(root, "Modelo");
        modelEt = field(root, "modelo");
        Button pick = new Button(this);
        pick.setText("Elegir de la lista de modelos del proveedor");
        pick.setAllCaps(false);
        pick.setOnClickListener(v -> pickModel());
        root.addView(pick);

        label(root, "Modelo de visión (para pantallazos; debe aceptar imágenes)");
        visionEt = field(root, "modelo con visión");

        label(root, "URL base (API compatible con OpenAI)");
        urlEt = field(root, "https://…/v1");
        urlEt.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);

        label(root, "Seguridad");
        confirmAll = new CheckBox(this);
        confirmAll.setText("Pedir confirmación para TODOS los comandos de shell "
                + "(los que borran, mueven o sobrescriben siempre la piden)");
        confirmAll.setTextColor(TEXT);
        confirmAll.setChecked(Prefs.confirmAllShell(this));
        root.addView(confirmAll);

        label(root, "Control de pantalla (leer/tocar/escribir en otras apps)");
        Button apps = new Button(this);
        apps.setAllCaps(false);
        apps.setText("Apps autorizadas (" + Prefs.screenApps(this).size() + ")");
        apps.setOnClickListener(v -> pickScreenApps(apps));
        root.addView(apps);
        Button a11y = new Button(this);
        a11y.setAllCaps(false);
        a11y.setText(ScreenService.get() != null ? "Servicio de control: ✅ activo" : "Servicio de control: ⛔ inactivo — activar");
        a11y.setOnClickListener(v -> {
            if (!ScreenService.enableWithSecureSettings(this) || ScreenService.get() == null)
                startActivity(new android.content.Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS));
        });
        root.addView(a11y);

        label(root, "Máximo de pasos (herramientas) por tarea");
        stepsEt = field(root, "25");
        stepsEt.setInputType(InputType.TYPE_CLASS_NUMBER);
        stepsEt.setText(String.valueOf(Prefs.maxSteps(this)));

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setPadding(0, dp(18), 0, 0);
        Button test = new Button(this);
        test.setText("Probar conexión");
        test.setAllCaps(false);
        test.setOnClickListener(v -> testConnection());
        Button save = new Button(this);
        save.setText("Guardar");
        save.setAllCaps(false);
        save.setOnClickListener(v -> { saveAll(); finish(); });
        row.addView(test, new LinearLayout.LayoutParams(0, -2, 1f));
        row.addView(save, new LinearLayout.LayoutParams(0, -2, 1f));
        root.addView(row);

        TextView note = new TextView(this);
        note.setTextColor(MUTED);
        note.setTextSize(12);
        note.setPadding(0, dp(16), 0, 0);
        note.setText("Todos los proveedores se usan vía su endpoint compatible con OpenAI (/chat/completions) con "
                + "llamadas a herramientas. El modelo debe soportar 'tools'. Para Ollama/LM Studio usa 'Personalizado' "
                + "con la IP de tu PC (p. ej. http://192.168.1.10:11434/v1) y deja la key vacía.");
        root.addView(note);

        setContentView(sv);

        String active = Prefs.provider(this);
        spinner.setSelection(Providers.indexOf(active));
        load(active);
        spinner.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override public void onItemSelected(AdapterView<?> p, View v, int pos, long id) {
                String newId = Providers.ALL.get(pos).id;
                if (newId.equals(shownId)) return;
                storeShown();
                load(newId);
            }
            @Override public void onNothingSelected(AdapterView<?> p) {}
        });
    }

    private void load(String id) {
        shownId = id;
        keyEt.setText(Prefs.key(this, id));
        modelEt.setText(Prefs.model(this, id));
        visionEt.setText(Prefs.visionModel(this, id));
        urlEt.setText(Prefs.baseUrl(this, id));
    }

    private void storeShown() {
        if (shownId != null)
            Prefs.save(this, shownId, keyEt.getText().toString(), modelEt.getText().toString(), urlEt.getText().toString());
        if (shownId != null) Prefs.setVisionModel(this, shownId, visionEt.getText().toString());
    }

    private void saveAll() {
        storeShown();
        Prefs.setProvider(this, shownId);
        Prefs.setConfirmAllShell(this, confirmAll.isChecked());
        try {
            Prefs.setMaxSteps(this, Math.max(1, Math.min(200, Integer.parseInt(stepsEt.getText().toString().trim()))));
        } catch (NumberFormatException ignored) {}
        Toast.makeText(this, "Guardado: " + Providers.get(shownId).name, Toast.LENGTH_SHORT).show();
    }

    private LlmClient currentClient() {
        return new LlmClient(urlEt.getText().toString().trim(), keyEt.getText().toString().trim(),
                modelEt.getText().toString().trim());
    }

    private void testConnection() {
        LlmClient c = currentClient();
        Toast.makeText(this, "Probando…", Toast.LENGTH_SHORT).show();
        new Thread(() -> {
            String result;
            try {
                JSONArray msgs = new JSONArray().put(new JSONObject().put("role", "user").put("content", "Reply with just: OK"));
                JSONObject m = c.chat(msgs, Tools.definitions());
                result = "✅ Conexión correcta.\nRespuesta: " + LlmClient.shorten(m.optString("content", m.toString()), 300);
            } catch (Exception e) {
                result = "❌ " + e.getMessage();
            }
            final String r = result;
            runOnUiThread(() -> new AlertDialog.Builder(this).setTitle("Prueba").setMessage(r)
                    .setPositiveButton("OK", null).show());
        }).start();
    }

    /** Multi-choice list of launchable apps; checked ones are allowed for screen control. */
    private void pickScreenApps(Button button) {
        android.content.pm.PackageManager pm = getPackageManager();
        android.content.Intent main = new android.content.Intent(android.content.Intent.ACTION_MAIN)
                .addCategory(android.content.Intent.CATEGORY_LAUNCHER);
        java.util.TreeMap<String, String> byLabel = new java.util.TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        for (android.content.pm.ResolveInfo ri : pm.queryIntentActivities(main, 0)) {
            String pkg = ri.activityInfo.packageName;
            if (pkg.equals(getPackageName())) continue;
            byLabel.put(ri.loadLabel(pm) + "  ·  " + pkg, pkg);
        }
        java.util.Set<String> allowed = Prefs.screenApps(this);
        // Keep authorized apps that are not launchable (rare) so they are not lost.
        String[] labels = byLabel.keySet().toArray(new String[0]);
        String[] pkgs = byLabel.values().toArray(new String[0]);
        boolean[] checked = new boolean[pkgs.length];
        for (int i = 0; i < pkgs.length; i++) checked[i] = allowed.contains(pkgs[i]);
        new AlertDialog.Builder(this)
                .setTitle("Apps donde el asistente puede leer y tocar la pantalla")
                .setMultiChoiceItems(labels, checked, (d, which, isChecked) -> checked[which] = isChecked)
                .setPositiveButton("Guardar", (d, w) -> {
                    java.util.Set<String> set = Prefs.screenApps(this);
                    for (int i = 0; i < pkgs.length; i++) { if (checked[i]) set.add(pkgs[i]); else set.remove(pkgs[i]); }
                    Prefs.setScreenApps(this, set);
                    button.setText("Apps autorizadas (" + set.size() + ")");
                })
                .setNegativeButton("Cancelar", null)
                .show();
    }

    private void pickModel() {
        LlmClient c = currentClient();
        Toast.makeText(this, "Cargando modelos…", Toast.LENGTH_SHORT).show();
        new Thread(() -> {
            try {
                List<String> models = c.listModels();
                runOnUiThread(() -> showModelPicker(models));
            } catch (Exception e) {
                runOnUiThread(() -> Toast.makeText(this, "No se pudo listar: " + e.getMessage(), Toast.LENGTH_LONG).show());
            }
        }).start();
    }

    private void showModelPicker(List<String> all) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(16), dp(8), dp(16), 0);
        EditText filter = new EditText(this);
        filter.setHint("Filtrar (ej. free, nemotron, llama)");
        filter.setSingleLine(true);
        box.addView(filter);
        ListView lv = new ListView(this);
        List<String> shown = new ArrayList<>(all);
        ArrayAdapter<String> ad = new ArrayAdapter<>(this, android.R.layout.simple_list_item_1, shown);
        lv.setAdapter(ad);
        box.addView(lv, new LinearLayout.LayoutParams(-1, dp(380)));
        AlertDialog dlg = new AlertDialog.Builder(this).setTitle(all.size() + " modelos").setView(box)
                .setNegativeButton("Cerrar", null).show();
        filter.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) {}
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) {}
            @Override public void afterTextChanged(Editable s) {
                String[] terms = s.toString().toLowerCase(Locale.ROOT).trim().split("\\s+");
                shown.clear();
                for (String m : all) {
                    boolean ok = true;
                    for (String t : terms) if (!m.toLowerCase(Locale.ROOT).contains(t)) { ok = false; break; }
                    if (ok) shown.add(m);
                }
                ad.notifyDataSetChanged();
            }
        });
        lv.setOnItemClickListener((p, v, pos, id) -> {
            modelEt.setText(shown.get(pos));
            dlg.dismiss();
        });
    }
}
