package it.ampy.ampycam;

import android.app.Activity;
import android.app.AlertDialog;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.view.Gravity;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;

/** ⚙ AmpyCam settings (menu-style, like the red/blue tabs of an EOS body). */
public class SettingsActivity extends Activity {
    private CamPrefs p;
    private Theme th;
    private LinearLayout list;

    int dp(float v) { return Math.round(v * getResources().getDisplayMetrics().density); }

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        p = CamPrefs.get(this);
        th = Theme.load(this);
        ScrollView sv = new ScrollView(this);
        sv.setBackgroundColor(th.bg);
        sv.setFitsSystemWindows(true);
        list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        list.setPadding(dp(16), dp(16), dp(16), dp(32));
        sv.addView(list);
        setContentView(sv);
        build();
    }

    private TextView text(String s, float sp, int c, boolean bold) {
        TextView t = new TextView(this);
        t.setText(s); t.setTextSize(sp); t.setTextColor(c);
        t.setTypeface(bold ? Ui.MONO_BOLD : Ui.MONO); t.setLetterSpacing(0.05f);
        return t;
    }
    private void section(String s) {
        TextView t = text("■ " + s, 12, th.secondary, true);
        t.setPadding(0, dp(20), 0, dp(4));
        list.addView(t);
    }
    private LinearLayout card() {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable g = new GradientDrawable(); g.setColor(th.panel); g.setStroke(dp(1), th.border); g.setCornerRadius(dp(th.round));
        c.setBackground(g);
        c.setPadding(dp(14), dp(11), dp(14), dp(11));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2); lp.topMargin = dp(8);
        list.addView(c, lp);
        return c;
    }
    interface IntCb { void on(int i); }
    private void choice(String title, String[] labels, int sel, IntCb cb) {
        LinearLayout c = card();
        c.addView(text(title, 11, th.muted, false));
        c.addView(text(labels[Math.max(0, Math.min(labels.length - 1, sel))] + "  ▾", 15, th.accent, true));
        c.setOnClickListener(v -> new AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert).setTitle(title)
            .setSingleChoiceItems(labels, sel, (d, i) -> { cb.on(i); d.dismiss(); rebuild(); }).show());
    }
    private void toggle(String key, String title, String sub, boolean def) {
        LinearLayout c = card();
        Switch s = new Switch(this);
        s.setText(title); s.setTextColor(th.fg); s.setTextSize(14); s.setTypeface(Ui.MONO);
        s.setChecked(p.b(key, def));
        s.setOnCheckedChangeListener((b, v) -> p.put(key, v));
        c.addView(s);
        if (sub != null) c.addView(text(sub, 11, th.muted, false));
    }
    private void msSlider(String title, String key, int min, int max, int def) {
        LinearLayout c = card();
        TextView t = text(title + ": " + label(p.i(key, def)), 11, th.muted, false);
        c.addView(t);
        android.widget.SeekBar sb = new android.widget.SeekBar(this);
        sb.setMax((max - min) / 10); sb.setProgress((p.i(key, def) - min) / 10);
        sb.setOnSeekBarChangeListener(new android.widget.SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(android.widget.SeekBar b, int pr, boolean u) { int v = min + pr * 10; t.setText(title + ": " + label(v)); if (u) p.put(key, v); }
            @Override public void onStartTrackingTouch(android.widget.SeekBar b) { }
            @Override public void onStopTrackingTouch(android.widget.SeekBar b) { }
        });
        c.addView(sb);
        c.addView(text("0 = nessuna animazione · tocca il valore per scriverlo", 10, th.muted, false));
        t.setOnClickListener(v -> {
            android.widget.EditText e = new android.widget.EditText(this);
            e.setInputType(android.text.InputType.TYPE_CLASS_NUMBER); e.setText(String.valueOf(p.i(key, def)));
            new AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert).setTitle(title + " (ms)").setView(e)
                .setPositiveButton("OK", (d, w) -> {
                    try { int nv = Math.max(min, Math.min(max, Integer.parseInt(e.getText().toString().trim()))); p.put(key, nv); sb.setProgress((nv - min) / 10); t.setText(title + ": " + label(nv)); }
                    catch (Exception ignored) { }
                }).setNegativeButton("ANNULLA", null).show();
        });
    }
    private void intSlider(String title, String key, int min, int max, int def, String unit) {
        LinearLayout c = card();
        TextView t = text(title + ": " + p.i(key, def) + unit, 11, th.muted, false);
        c.addView(t);
        android.widget.SeekBar sb = new android.widget.SeekBar(this);
        sb.setMax(max - min); sb.setProgress(p.i(key, def) - min);
        sb.setOnSeekBarChangeListener(new android.widget.SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(android.widget.SeekBar b, int pr, boolean u) { t.setText(title + ": " + (pr + min) + unit); if (u) p.put(key, pr + min); }
            @Override public void onStartTrackingTouch(android.widget.SeekBar b) { }
            @Override public void onStopTrackingTouch(android.widget.SeekBar b) { }
        });
        c.addView(sb);
    }
    private static String label(int ms) { return ms == 0 ? "OFF" : ms + " ms"; }

    private void rebuild() { list.removeAllViews(); build(); }

    private void build() {
        list.addView(text("// AMPYCAM", 22, th.accent, true));
        list.addView(text("Fotocamera cyber con controlli da reflex Canon", 12, th.muted, false));

        section("ASPETTO");
        int ti = 0; for (int i = 0; i < Theme.KEYS.length; i++) if (Theme.KEYS[i].equals(p.theme())) ti = i;
        choice("TEMA (come AmpyRocket / AmpyRAW)", Theme.NAMES, ti, i -> { p.put("theme", Theme.KEYS[i]); th = Theme.load(this); ((ScrollView) list.getParent()).setBackgroundColor(th.bg); });
        String fx = p.s("fx", "glitch"); int fi = 0;
        String[] fl = new String[ShutterFx.PHOTO_KEYS.length];
        for (int i = 0; i < fl.length; i++) { fl[i] = ShutterFx.PHOTO_NAMES[i] + " — " + ShutterFx.PHOTO_DESC[i]; if (ShutterFx.PHOTO_KEYS[i].equals(fx)) fi = i; }
        choice("EFFETTO SCATTO FOTO", fl, fi, i -> p.put("fx", ShutterFx.PHOTO_KEYS[i]));
        String vfx = p.s("vfx", "rec_glitch"); int vi = 0;
        String[] vl = new String[ShutterFx.VIDEO_KEYS.length];
        for (int i = 0; i < vl.length; i++) { vl[i] = ShutterFx.VIDEO_NAMES[i] + " — " + ShutterFx.VIDEO_DESC[i]; if (ShutterFx.VIDEO_KEYS[i].equals(vfx)) vi = i; }
        choice("EFFETTO AVVIO / STOP VIDEO", vl, vi, i -> p.put("vfx", ShutterFx.VIDEO_KEYS[i]));
        msSlider("ANIMAZIONE BARRA CANON IN ROTAZIONE (serpente)", "snakeMs", 0, 3000, 900);
        choice("STILE MOVIMENTO BARRA", HudView.SNAKE_STYLES, p.i("snakeStyle", 0), i -> p.put("snakeStyle", i));
        choice("ANDAMENTO (easing)", HudView.SNAKE_EASES, p.i("snakeEase", 0), i -> p.put("snakeEase", i));
        intSlider("AMPIEZZA ONDULAZIONE", "snakeAmp", 0, 100, 32, " %");
        intSlider("NUMERO DI ONDE (decimi)", "snakeWaves", 5, 40, 16, "");
        intSlider("VELOCITÀ ONDULAZIONE", "snakeWaveSpeed", 0, 40, 18, "");
        intSlider("SCIE (copie dietro)", "snakeTrail", 0, 6, 2, "");
        toggle("liveStyle", "Picture Style nel mirino", "Anteprima dal vivo del look scelto (come la simulazione Canon)", true);

        section("SCATTO");
        choice("QUALITÀ JPEG",new String[]{"ULTRA · Q100","FINE · Q95","NORMALE · Q85"},p.i("jpegQ",100)>=100?0:p.i("jpegQ",100)>=95?1:2,i->p.put("jpegQ",new int[]{100,95,85}[i]));
        toggle("losslessMaster","Master PNG senza perdita","Copia aggiuntiva del risultato elaborato, senza compressione con perdita; più spazio.",false);
        toggle("testWatermark","Test watermark symbol","Originale pulito · Fusion: stella · AI Fusion: cervello. Solo JPEG di confronto.",false);
        choice("RESTAURO NEURALE",new String[]{"ADAPTIVE · preserva dettaglio","FULL · tutti i tasselli"},p.i("neuralMode",0)==1?1:0,i->p.put("neuralMode",i));
        toggle("zoomSr","Super Resolution adattiva zoom","Ricostruzione dai campioni registrati prima dell’IA se fasi e memoria sufficienti.",true);
        toggle("opticalRestore","Restauro ottico adattivo","Riduzione cromatica e recupero contrasto locale conservativo ad alto zoom.",true);
        toggle("fullSr","SR2× nativa · sperimentale","File SR2X separato a 1×, solo con fasi subpixel sufficienti e memoria disponibile. Più tempo e spazio.",false);
        toggle("sound", "Suono otturatore", null, true);
        toggle("haptics", "Vibrazione", null, true);
        toggle("volShutter", "Tasti volume = pulsante di scatto", "Tieni premuto con RAFFICA per lo scatto continuo", true);
        toggle("mirrorFront", "Specchia le foto della fotocamera frontale", null, true);
        toggle("faces", "Rilevamento volti (AF + Ritratto)", null, true);

        section("PERFORMANCE · NATIVE");
        toggle("nativeAafe","Motore AAFE Rust + ARM NEON","ON: accumulo Rust ARM64 NEON; OFF: Java AAFE per confronto. Richiede AAFE attivo.",true);
        toggle("aafe","AAFE · Adaptive Fusion Engine","Cache contorni, campo di moto separabile e fusione parallela. OFF = algoritmo precedente per confronto.",true);
        choice("PROFILO",new String[]{"ENERGY SAVER","BALANCED","MAXIMUM PERFORMANCE · default"},p.i("performance",2),i->p.put("performance",i));
        choice("MOTORE IA",new String[]{RuntimeBridge.modern()?"AUTO · LiteRT GPU / CPU":"AUTO · NNAPI / CPU",RuntimeBridge.modern()?"LiteRT CPU":"TFLite CPU",RuntimeBridge.modern()?"GPU richiesto (fallback CPU)":"NNAPI richiesto (fallback CPU)"},p.i("aiBackend",0),i->p.put("aiBackend",i));
        LinearLayout job=card();job.addView(text("CODA FUSION · PAUSA / RIPRENDI / ANNULLA",13,th.accent,true));job.setOnClickListener(v->FusionService.showControls(this));
        section("DEBUG / BENCHMARK · TILE ENGINE");
        int[] bs={1,2,4,8,16};int bi=2;for(int i=0;i<bs.length;i++)if(bs[i]==p.i("requestedBatch",4))bi=i;
        choice("BATCH NEURALE",new String[]{"1","2","4","8","16"},bi,i->p.put("requestedBatch",bs[i]));
        toggle("debugEnabled","Abilita modalità debug","Produce file diagnostici separati; non altera gli originali.",false);
        toggle("debugBenchmark","Benchmark automatico al prossimo scatto Fusion","Stessa immagine, tutti i batch selezionati, quattro quadranti sequenziali e report ZIP.",false);
        choice("SUITE BENCHMARK",new String[]{"1 · 2 · 4 · 8 · 16","4 · 8 · 16","1 · 4","Solo batch selezionato"},p.i("debugSuite",0),i->p.put("debugSuite",i));
        choice("BACKEND TEST",new String[]{RuntimeBridge.modern()?"AUTO · LiteRT GPU / CPU":"AUTO · NNAPI / CPU","Solo CPU",RuntimeBridge.modern()?"GPU richiesto (fallback CPU)":"NNAPI richiesto (fallback CPU)"},p.i("debugBackend",0),i->p.put("debugBackend",i));
        toggle("debugCollage","Collage 2×2 senza stitching","Quadranti incollati senza feathering né uniformazione finale.",true);
        toggle("debugQuadrants","Salva quadranti interi separati","PNG senza perdita nel report ZIP; maggiore spazio.",false);
        toggle("debugBorders","Mostra linee griglia","Linee diagnostiche solo sul collage esportato.",false);
        toggle("debugLabels","Watermark matrice","Q01 [1,1], Q02 [1,2], Q03 [2,1], Q04 [2,2]; batch e backend.",true);
        choice("OVERLAP CONTESTO",new String[]{"0 px · bordi grezzi","32 px","64 px","96 px"},Math.max(0,Math.min(3,p.i("debugOverlap",0)/32)),i->p.put("debugOverlap",i*32));
        toggle("debugFull","Full neural benchmark","Disabilita il salto selettivo dei tasselli per confrontare lo stesso carico.",false);
        toggle("debugNeural","Stage neurale","Abilita inferenze nei test.",true);
        toggle("debugProtection","Protezione microdettagli","Limita il residual quando diminuisce il contrasto.",true);
        toggle("debugFeedback","Quality feedback locale","Controllo dei contorni dentro ogni quadrante.",true);
        toggle("debugOptical","Restauro ottico locale","Applica il filtro cromatico e dei contorni ai quadranti.",true);
        toggle("debugVulkan","Vulkan locale","Esegue il passaggio GPU nei quadranti del test.",true);
        section("ASSISTENZA AL FUOCO / ESPOSIZIONE");
        int[] pc = {0xffff2bd6, 0xff00ffe2, 0xffff2b4e, 0xffffd16a, 0xffffffff};
        String[] pcn = {"MAGENTA", "CIANO", "ROSSO", "GIALLO", "BIANCO"};
        int pci = 0; for (int i = 0; i < pc.length; i++) if (pc[i] == p.i("peakColor", pc[0])) pci = i;
        choice("COLORE FOCUS PEAKING", pcn, pci, i -> p.put("peakColor", pc[i]));
        int[] pl = {30, 60, 85}; String[] pln = {"BASSO", "MEDIO", "ALTO"};
        int pli = 1; for (int i = 0; i < pl.length; i++) if (pl[i] == p.i("peakLevel", 60)) pli = i;
        choice("SENSIBILITÀ PEAKING", pln, pli, i -> p.put("peakLevel", pl[i]));
        int[] zl = {230, 240, 245, 250}; String[] zln = {"90%", "95%", "98%", "100%"};
        int zli = 2; for (int i = 0; i < zl.length; i++) if (zl[i] == p.i("zebraLevel", 245)) zli = i;
        choice("SOGLIA ZEBRA", zln, zli, i -> p.put("zebraLevel", zl[i]));

        section("VIDEO");
        String[] res = {"720", "1080", "2160"}; String[] resN = {"HD 1280×720", "FULL HD 1920×1080", "4K UHD 3840×2160"};
        int ri = 1; for (int i = 0; i < res.length; i++) if (res[i].equals(p.s("videoRes", "1080"))) ri = i;
        choice("RISOLUZIONE", resN, ri, i -> p.put("videoRes", res[i]));
        int[] fps = {24, 30, 60}; int fpi = 1; for (int i = 0; i < fps.length; i++) if (fps[i] == p.i("videoFps", 30)) fpi = i;
        choice("FREQUENZA FOTOGRAMMI", new String[]{"24p (cinema)", "30p", "60p (fluido)"}, fpi, i -> p.put("videoFps", fps[i]));
        toggle("hevc", "Codec HEVC (H.265)", "File più piccoli; disattiva per la massima compatibilità (H.264)", false);
        toggle("stab", "Stabilizzazione digitale", null, true);

        section("FILE");
        TextView info = text("Cartella: DCIM/AmpyCam · nomi IMG_xxxx.JPG / .DNG, MVI_xxxx.MP4\nScatti totali (shutter count): " + p.shutterCount()
            + "\nProssimo file: " + ImageSaver.name(p.i("fileNo", 0) + 1, "JPG"), 12, th.fg, false);
        LinearLayout c = card(); c.addView(info);
        LinearLayout r = card();
        r.addView(text("AZZERA NUMERAZIONE FILE", 14, th.warn, true));
        r.setOnClickListener(v -> new AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
            .setTitle("Azzera numerazione?").setMessage("Il prossimo file sarà IMG_0001. Le foto esistenti non vengono toccate.")
            .setPositiveButton("AZZERA", (d, w) -> { p.put("fileNo", 0); rebuild(); }).setNegativeButton("ANNULLA", null).show());

        section("AGGIORNAMENTI");
        toggle("autoUpdate","Auto update GitHub","Controllo e download automatici su Wi-Fi, firma verificata.",true);
        toggle("autoInstall","Installazione automatica","Quando Android lo consente, aggiorna l’app senza conferma aggiuntiva. Non durante Fusion o video.",true);
        LinearLayout update=card();update.addView(text("CONTROLLA AGGIORNAMENTI ORA",14,th.accent,true));update.setOnClickListener(v->new AlertDialog.Builder(this).setMessage("AmpyCam3 Native: APK sperimentale dal ramo ampycam3-native. Aggiornamento automatico disabilitato.").setPositiveButton("OK",null).show());
        section("ABOUT");
        String ver = "?";
        try { ver = getPackageManager().getPackageInfo(getPackageName(), 0).versionName; } catch (Exception ignored) { }
        TextView about = text("AmpyCam " + ver + "\nCreatore: Davide Fraccaro · GitHub Frak89\nFamiglia Ampy: AmpyRocket · AmpyLink · AmpyRAW Cyberdark", 12, th.muted, false);
        about.setGravity(Gravity.START);
        card().addView(about);
    }
}
