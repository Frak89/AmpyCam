package it.ampy.ampycam;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.widget.Toast;
import java.lang.ref.WeakReference;
import java.net.HttpURLConnection;
import java.net.URL;
import java.io.InputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.Executors;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Pattern;
import java.util.regex.Matcher;
import org.json.JSONObject;
import org.json.JSONArray;

/** Automatically discover official releases; installation stays under Android/user control. */
final class AutoUpdate {
    private static final String API="https://api.github.com/repos/Frak89/AmpyCam/releases/tags/ampycam2-beta";
    private static final String DOWNLOAD="https://github.com/Frak89/AmpyCam/releases/download/ampycam2-beta/AmpyCam2.apk";
    private static final ExecutorService IO=Executors.newSingleThreadExecutor();
    private static final AtomicBoolean CHECKING=new AtomicBoolean();
    private static final long INTERVAL=6*60*60*1000L;
    static void check(Activity activity,boolean manual){
        CamPrefs prefs=CamPrefs.get(activity);
        if(!manual&&!prefs.b("autoUpdate",true))return;
        if(!manual&&System.currentTimeMillis()-prefs.l("lastUpdateCheck",0)<INTERVAL)return;
        if(!CHECKING.compareAndSet(false,true))return;
        WeakReference<Activity> ref=new WeakReference<>(activity);
        android.content.Context ctx=activity.getApplicationContext();
        IO.execute(()->{
            try{
                long installed=Build.VERSION.SDK_INT>=28?ctx.getPackageManager().getPackageInfo(ctx.getPackageName(),0).getLongVersionCode():ctx.getPackageManager().getPackageInfo(ctx.getPackageName(),0).versionCode;
                HttpURLConnection con=(HttpURLConnection)new URL(API).openConnection();
                con.setConnectTimeout(7000);con.setReadTimeout(7000);con.setRequestProperty("Accept","application/vnd.github+json");con.setRequestProperty("User-Agent","AmpyCam2-Updater");
                JSONObject json;
                try{
                    if(con.getResponseCode()!=200)throw new java.io.IOException("GitHub "+con.getResponseCode());
                    try(InputStream in=con.getInputStream();ByteArrayOutputStream out=new ByteArrayOutputStream()){
                        byte[] b=new byte[4096];int n;while((n=in.read(b))!=-1){if(out.size()+n>262144)throw new java.io.IOException("Release metadata too large");out.write(b,0,n);}
                        json=new JSONObject(new String(out.toByteArray(),StandardCharsets.UTF_8));
                    }
                }finally{con.disconnect();}
                if(json.optBoolean("draft")||!"ampycam2-beta".equals(json.optString("tag_name")))throw new java.io.IOException("Release invalida");
                Matcher m=Pattern.compile("versionCode=(\\d+)").matcher(json.optString("body"));
                if(!m.find())throw new java.io.IOException("Versione release non disponibile");
                long remote=Long.parseLong(m.group(1));boolean found=false;
                JSONArray assets=json.getJSONArray("assets");
                for(int i=0;i<assets.length();i++){JSONObject a=assets.getJSONObject(i);if("AmpyCam2.apk".equals(a.optString("name"))&&DOWNLOAD.equals(a.optString("browser_download_url"))&&a.optLong("size")>0)found=true;}
                if(!found)throw new java.io.IOException("APK non disponibile");
                prefs.put("lastUpdateCheck",System.currentTimeMillis());
                if(remote>installed){
                    Activity act=ref.get();if(act!=null)act.runOnUiThread(()->{
                        if(act.isFinishing()||act.isDestroyed())return;
                        new AlertDialog.Builder(act).setTitle("Aggiornamento disponibile").setMessage(json.optString("name","AmpyCam2")+" · build "+remote+"\nScarica l’APK ufficiale da GitHub e conferma l’installazione in Android. La firma deve corrispondere.")
                        .setPositiveButton("SCARICA", (d,w)->{try{act.startActivity(new Intent(Intent.ACTION_VIEW,Uri.parse(DOWNLOAD)));}catch(RuntimeException e){Toast.makeText(act,"Browser non disponibile",Toast.LENGTH_LONG).show();}})
                        .setNegativeButton("PIÙ TARDI",null).show();
                    });
                }else if(manual)message(ref,"AmpyCam2 è aggiornato");
            }catch(Exception e){android.util.Log.w("AmpyCam2","Update check",e);if(manual)message(ref,"Aggiornamento non verificabile: "+e.getMessage());}
            finally{CHECKING.set(false);}
        });
    }
    private static void message(WeakReference<Activity> ref,String text){Activity a=ref.get();if(a!=null)a.runOnUiThread(()->{if(!a.isFinishing()&&!a.isDestroyed())Toast.makeText(a,text,Toast.LENGTH_LONG).show();});}
}
