package it.ampy.ampycam;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.DownloadManager;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.widget.Toast;
import java.lang.ref.WeakReference;
import java.net.HttpURLConnection;
import java.net.URL;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.Locale;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Pattern;
import java.util.regex.Matcher;
import org.json.JSONObject;
import org.json.JSONArray;

/** Official release discovery, bounded automatic download, package/signature verification, user-approved install. */
final class AutoUpdate {
    private static final String API="https://api.github.com/repos/Frak89/AmpyCam/releases/tags/ampycam2-beta";
    private static final String DOWNLOAD="https://github.com/Frak89/AmpyCam/releases/download/ampycam2-beta/AmpyCam2.apk";
    private static final ExecutorService IO=Executors.newSingleThreadExecutor();
    private static final Handler MAIN=new Handler(Looper.getMainLooper());
    private static final AtomicBoolean CHECKING=new AtomicBoolean();
    private static final long INTERVAL=6*60*60*1000L;
    private static boolean dialogOpen;
    private static final AtomicBoolean INSTALLING=new AtomicBoolean();
    private static long installed(Context c)throws Exception{
        PackageInfo i=c.getPackageManager().getPackageInfo(c.getPackageName(),0);
        return Build.VERSION.SDK_INT>=28?i.getLongVersionCode():i.versionCode;
    }
    private static File file(Context c,long version)throws Exception{
        File dir=c.getExternalFilesDir(null);if(dir==null)throw new java.io.IOException("Memoria esterna non disponibile");
        return new File(dir,"ampycam2-update-"+version+".apk");
    }
    static void check(Activity activity,boolean manual){
        CamPrefs prefs=CamPrefs.get(activity);
        if(!manual&&!prefs.b("autoUpdate",true))return;
        if(!CHECKING.compareAndSet(false,true))return;
        WeakReference<Activity> ref=new WeakReference<>(activity);
        Context ctx=activity.getApplicationContext();
        IO.execute(()->{
            try{
                long local=installed(ctx),pending=prefs.l("updateId",-1),version=prefs.l("updateVersion",0);
                if(pending>=0&&version>local){handlePending(ctx,prefs,ref,manual);return;}
                if(pending>=0){clear(ctx,prefs,true);}
                if(!manual&&System.currentTimeMillis()-prefs.l("lastUpdateCheck",0)<INTERVAL)return;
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
                long remote=Long.parseLong(m.group(1)),size=0;String sha="";
                JSONArray assets=json.getJSONArray("assets");
                for(int i=0;i<assets.length();i++){JSONObject a=assets.getJSONObject(i);
                    if("AmpyCam2.apk".equals(a.optString("name"))&&DOWNLOAD.equals(a.optString("browser_download_url"))){size=a.optLong("size");sha=a.optString("digest").replaceFirst("^sha256:","");break;}}
                if(!sha.matches("[0-9a-fA-F]{64}")){Matcher digest=Pattern.compile("sha256=([0-9a-fA-F]{64})").matcher(json.optString("body"));if(digest.find())sha=digest.group(1);}
                if(size<=0||size>250L*1024*1024||!sha.matches("[0-9a-fA-F]{64}"))throw new java.io.IOException("APK o checksum non disponibile");
                prefs.put("lastUpdateCheck",System.currentTimeMillis());
                if(remote>local){
                    File dest=file(ctx,remote);if(dest.exists()&&!dest.delete())throw new java.io.IOException("Cache aggiornamento");
                    DownloadManager dm=(DownloadManager)ctx.getSystemService(Context.DOWNLOAD_SERVICE);
                    DownloadManager.Request req=new DownloadManager.Request(Uri.parse(DOWNLOAD))
                        .setTitle("AmpyCam2 · aggiornamento").setDescription("Build "+remote).setMimeType("application/vnd.android.package-archive")
                        .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE).setAllowedOverRoaming(false)
                        .setDestinationInExternalFilesDir(ctx,null,dest.getName());
                    if(!manual)req.setAllowedNetworkTypes(DownloadManager.Request.NETWORK_WIFI);
                    long id=dm.enqueue(req);
                    prefs.put("updateId",id);prefs.put("updateVersion",remote);prefs.put("updateBytes",size);prefs.put("updateSha",sha.toLowerCase(Locale.US));
                    message(ref,manual?"Download aggiornamento avviato":"Aggiornamento disponibile · download Wi-Fi");
                    schedule(ref);
                }else if(manual)message(ref,"AmpyCam2 è aggiornato");
            }catch(Exception e){android.util.Log.w("AmpyCam2","Update check",e);if(manual)message(ref,"Aggiornamento non verificabile: "+e.getMessage());}
            finally{CHECKING.set(false);}
        });
    }
    private static void schedule(WeakReference<Activity> ref){
        MAIN.postDelayed(()->{Activity a=ref.get();if(a!=null&&!a.isFinishing()&&!a.isDestroyed()&&a.hasWindowFocus())check(a,false);},3000);
    }
    private static void handlePending(Context c,CamPrefs prefs,WeakReference<Activity> ref,boolean manual)throws Exception{
        long id=prefs.l("updateId",-1),version=prefs.l("updateVersion",0);
        DownloadManager dm=(DownloadManager)c.getSystemService(Context.DOWNLOAD_SERVICE);
        int state=DownloadManager.STATUS_FAILED;
        try(Cursor cur=dm.query(new DownloadManager.Query().setFilterById(id))){if(cur!=null&&cur.moveToFirst())state=cur.getInt(cur.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS));}
        if(state==DownloadManager.STATUS_FAILED){clear(c,prefs,true);prefs.put("lastUpdateCheck",0L);message(ref,"Download fallito · riprova nelle impostazioni");return;}
        if(state!=DownloadManager.STATUS_SUCCESSFUL){if(manual)message(ref,"Aggiornamento in download o in attesa di Wi-Fi");schedule(ref);return;}
        File apk=file(c,version);
        try{
            if(!apk.isFile()||apk.length()!=prefs.l("updateBytes",-1)||!sha256(apk).equalsIgnoreCase(prefs.s("updateSha","")))throw new SecurityException("Checksum APK non valido");
            PackageManager pm=c.getPackageManager();
            int flags=Build.VERSION.SDK_INT>=28?PackageManager.GET_SIGNING_CERTIFICATES:PackageManager.GET_SIGNATURES;
            PackageInfo incoming=pm.getPackageArchiveInfo(apk.getAbsolutePath(),flags),current=pm.getPackageInfo(c.getPackageName(),flags);
            if(incoming==null||!c.getPackageName().equals(incoming.packageName))throw new SecurityException("Pacchetto differente");
            long code=Build.VERSION.SDK_INT>=28?incoming.getLongVersionCode():incoming.versionCode;
            if(code!=version||code<=installed(c))throw new SecurityException("Versione APK non corrispondente");
            if(!signers(current).equals(signers(incoming))||signers(current).isEmpty())throw new SecurityException("Firma APK diversa da quella installata");
        }catch(Exception e){clear(c,prefs,true);message(ref,"Aggiornamento bloccato: "+e.getMessage());return;}
        Uri uri=dm.getUriForDownloadedFile(id);if(uri==null)throw new java.io.IOException("URI APK non disponibile");
        Activity a=ref.get();if(a==null)return;
        a.runOnUiThread(()->{
            if(a.isFinishing()||a.isDestroyed()||!a.hasWindowFocus()||dialogOpen||FusionService.isBusy())return;
            if(!manual&&System.currentTimeMillis()-prefs.l("updateDeferred",0)<30*60*1000L)return;
            if(a instanceof CameraActivity && !((CameraActivity)a).safeForUpdate())return;
            if(prefs.b("autoInstall",true)&&Build.VERSION.SDK_INT>=31&&a.getPackageManager().canRequestPackageInstalls()){
                if(prefs.l("installAttemptVersion",0)==version&&System.currentTimeMillis()-prefs.l("installAttemptTime",0)<30*60*1000L)return;
                installVerified(a,apk,version);return;
            }
            dialogOpen=true;
            AlertDialog dialog=new AlertDialog.Builder(a).setTitle("Aggiornamento verificato")
                .setMessage("AmpyCam2 · build "+version+"\nChecksum e firma verificati. Vuoi installare l’aggiornamento?")
                .setPositiveButton("INSTALLA",(d,w)->{
                    try{
                        if(Build.VERSION.SDK_INT>=26&&!a.getPackageManager().canRequestPackageInstalls()){
                            a.startActivity(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,Uri.parse("package:"+a.getPackageName())));return;
                        }
                        if(Build.VERSION.SDK_INT>=31&&prefs.b("autoInstall",true)){installVerified(a,apk,version);}
                        else {Intent install=new Intent(Intent.ACTION_VIEW).setDataAndType(uri,"application/vnd.android.package-archive").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);a.startActivity(install);}
                    }catch(RuntimeException e){Toast.makeText(a,"Installazione non disponibile: "+e.getMessage(),Toast.LENGTH_LONG).show();}
                }).setNegativeButton("PIÙ TARDI",(d,w)->prefs.put("updateDeferred",System.currentTimeMillis())).create();
            dialog.setOnDismissListener(d->dialogOpen=false);dialog.show();
        });
    }
    private static void installVerified(Activity a,File apk,long version){
        if(!INSTALLING.compareAndSet(false,true))return;
        Context c=a.getApplicationContext();CamPrefs prefs=CamPrefs.get(c);
        prefs.put("installAttemptVersion",version);prefs.put("installAttemptTime",System.currentTimeMillis());
        IO.execute(()->{
            android.content.pm.PackageInstaller pi=c.getPackageManager().getPackageInstaller();int id=-1;
            try{
                if(FusionService.isBusy())throw new IllegalStateException("Fusion in corso");
                android.content.pm.PackageInstaller.SessionParams sp=new android.content.pm.PackageInstaller.SessionParams(android.content.pm.PackageInstaller.SessionParams.MODE_FULL_INSTALL);
                sp.setAppPackageName(c.getPackageName());sp.setSize(apk.length());
                if(Build.VERSION.SDK_INT>=31)sp.setRequireUserAction(android.content.pm.PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED);
                id=pi.createSession(sp);
                try(android.content.pm.PackageInstaller.Session session=pi.openSession(id)){
                    try(InputStream in=new FileInputStream(apk);java.io.OutputStream out=session.openWrite("base.apk",0,apk.length())){
                        // Verify the exact bytes streamed into PackageInstaller, not just an earlier file snapshot.
                        MessageDigest digest=MessageDigest.getInstance("SHA-256");byte[] b=new byte[65536];int n;
                        while((n=in.read(b))!=-1){digest.update(b,0,n);out.write(b,0,n);}
                        StringBuilder hex=new StringBuilder();for(byte v:digest.digest())hex.append(String.format(Locale.US,"%02x",v&255));
                        if(!hex.toString().equalsIgnoreCase(prefs.s("updateSha","")))throw new SecurityException("Checksum cambiato");
                        session.fsync(out);
                    }
                    Intent callback=new Intent(c,UpdateReceiver.class).setAction("it.ampy.ampycam2.UPDATE_RESULT").putExtra("version",version);
                    android.app.PendingIntent pending=android.app.PendingIntent.getBroadcast(c,id,callback,android.app.PendingIntent.FLAG_UPDATE_CURRENT|android.app.PendingIntent.FLAG_MUTABLE);
                    session.commit(pending.getIntentSender());
                }
            }catch(Exception e){
                if(id>=0)try{pi.abandonSession(id);}catch(RuntimeException ignored){}
                prefs.put("installAttemptTime",0L);message(new WeakReference<>(a),"Installazione: "+e.getMessage());
            }finally{INSTALLING.set(false);}
        });
    }
    private static void clear(Context c,CamPrefs prefs,boolean remove){
        long id=prefs.l("updateId",-1);if(remove&&id>=0){try{((DownloadManager)c.getSystemService(Context.DOWNLOAD_SERVICE)).remove(id);}catch(RuntimeException ignored){}}
        prefs.put("updateId",-1L);prefs.put("updateVersion",0L);prefs.put("updateBytes",0L);prefs.put("updateSha","");prefs.put("updateDeferred",0L);
    }
    private static String sha256(File f)throws Exception{
        MessageDigest d=MessageDigest.getInstance("SHA-256");try(InputStream in=new FileInputStream(f)){byte[] b=new byte[65536];int n;while((n=in.read(b))!=-1)d.update(b,0,n);}
        StringBuilder s=new StringBuilder();for(byte b:d.digest())s.append(String.format(Locale.US,"%02x",b&255));return s.toString();
    }
    private static Set<Signature> signers(PackageInfo i){
        Signature[] sig=Build.VERSION.SDK_INT>=28?(i.signingInfo==null?null:i.signingInfo.getApkContentsSigners()):i.signatures;
        return sig==null?new HashSet<>():new HashSet<>(Arrays.asList(sig));
    }
    private static void message(WeakReference<Activity> ref,String text){Activity a=ref.get();if(a!=null)a.runOnUiThread(()->{if(!a.isFinishing()&&!a.isDestroyed())Toast.makeText(a,text,Toast.LENGTH_LONG).show();});}
}
