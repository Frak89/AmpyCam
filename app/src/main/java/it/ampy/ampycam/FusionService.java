package it.ampy.ampycam;

import android.app.*;
import android.content.*;
import android.content.pm.ServiceInfo;
import android.os.*;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** One explicitly requested photo job, independent of the camera activity lifecycle.
 * RAM-only queue: no background camera capture, no promise of recovery after force-stop. */
public final class FusionService extends Service {
    private static final String CHANNEL="ampy_fusion",TAG="AmpyFusion";
    private static final int RUNNING=681,COMPLETE=682;
    private static final ExecutorService WORK=Executors.newSingleThreadExecutor();
    private static final Handler MAIN=new Handler(Looper.getMainLooper());
    private static volatile boolean submitted;
    private static volatile FusionService instance;
    private PowerManager.WakeLock wake;
    private long notifiedAt;
    static final class Status {
        final long id;final int percent;final String stage;final boolean busy;final ImageSaver.Result result;
        Status(long id,int p,String stage,boolean busy,ImageSaver.Result result){this.id=id;percent=p;this.stage=stage;this.busy=busy;this.result=result;}
    }
    static volatile Status status;
    static boolean isBusy(){Status s=status;return s!=null&&s.busy;}
    static synchronized void begin(Context c,long id,int count){
        submitted=false;status=new Status(id,0,"ACQUISIZIONE 0/"+count,true,null);
        try{c.startForegroundService(new Intent(c,FusionService.class).putExtra("job",id));}
        catch(RuntimeException e){android.util.Log.w(TAG,"Foreground start unavailable",e);}
    }
    private static synchronized void update(long id,int percent,String stage,boolean busy,ImageSaver.Result result){
        Status s=status;if(s==null||s.id!=id||!s.busy)return;
        status=new Status(id,Math.max(s.percent,percent),stage,busy,result!=null?result:s.result);
        MAIN.post(()->{FusionService svc=instance;if(svc!=null)svc.render();});
    }
    static void captureProgress(Context c,long id,int done,int total){update(id,Math.min(24,24*done/Math.max(1,total)),"ACQUISIZIONE "+done+"/"+total,true,null);}
    static synchronized void submit(Context c,long id,MultiFrame.Batch batch,ImageSaver.Opts o,int fileNo){
        if(status==null||status.id!=id||!status.busy||submitted)throw new IllegalStateException("Fusion job unavailable");
        submitted=true;Context app=c.getApplicationContext();
        WORK.execute(()->{
            try{
                o.progress=p->update(id,p,phase(p),true,null);
                update(id,25,"ALLINEAMENTO",true,null);
                ImageSaver.Result result=ImageSaver.saveFusion(app,batch,o,fileNo,base->update(id,70,base.status,true,base));
                boolean fallback=result.name!=null&&result.name.startsWith("ORIG_")||result.status!=null&&result.status.contains("BASE SALVA");
                update(id,fallback?Math.min(99,status.percent):100,result.status,false,result);
            }catch(Exception|OutOfMemoryError e){android.util.Log.e(TAG,"Fusion",e);fail(app,id,"ERRORE · "+e.getClass().getSimpleName(),batch.original);}
            finally{o.progress=null;batch.frames.clear();}
        });
    }
    static void fail(Context c,long id,String msg,ImageSaver.Result original){update(id,0,msg,false,original);}
    private static String phase(int p){return p<40?"ALLINEAMENTO":p<61?"FUSIONE":p<70?"SALVATAGGIO BASE":p<88?"RESTAURO IA":p<94?"VULKAN / CPU":p<97?"CODIFICA JPEG":"SALVATAGGIO FINALE";}
    @Override public IBinder onBind(Intent intent){return null;}
    @Override public int onStartCommand(Intent intent,int flags,int startId){
        instance=this;
        NotificationManager nm=getSystemService(NotificationManager.class);
        nm.createNotificationChannel(new NotificationChannel(CHANNEL,"AmpyCam2 Fusion",NotificationManager.IMPORTANCE_LOW));
        Status s=status;
        try{
            Notification n=notification(s);
            if(Build.VERSION.SDK_INT>=35)startForeground(RUNNING,n,ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROCESSING);
            else startForeground(RUNNING,n);
            if(s!=null&&s.busy){PowerManager pm=getSystemService(PowerManager.class);if(wake==null){wake=pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK,"AmpyCam2:Fusion");wake.setReferenceCounted(false);}if(!wake.isHeld())wake.acquire(10*60*1000L);}
            render();
        }catch(RuntimeException e){android.util.Log.w(TAG,"Foreground unavailable",e);stopSelf();}
        return START_NOT_STICKY;
    }
    private Notification notification(Status s){
        Intent open=new Intent(this,CameraActivity.class);
        PendingIntent pi=PendingIntent.getActivity(this,0,open,PendingIntent.FLAG_IMMUTABLE|PendingIntent.FLAG_UPDATE_CURRENT);
        boolean running=s!=null&&s.busy;
        Notification.Builder b=new Notification.Builder(this,CHANNEL).setSmallIcon(android.R.drawable.ic_menu_camera).setContentTitle("AmpyCam2 · Fusion").setContentText(s==null?"Preparazione":s.percent+"% · "+s.stage).setContentIntent(pi).setOnlyAlertOnce(true).setOngoing(running).setAutoCancel(!running);
        if(running)b.setProgress(100,s.percent,false);
        return b.build();
    }
    private void render(){
        Status s=status;
        if(s==null){stopForeground(STOP_FOREGROUND_REMOVE);stopSelf();return;}
        NotificationManager nm=getSystemService(NotificationManager.class);
        if(s.busy){long now=SystemClock.elapsedRealtime();if(now-notifiedAt>=400){notifiedAt=now;try{nm.notify(RUNNING,notification(s));}catch(RuntimeException ignored){}}}
        else {try{nm.notify(COMPLETE,notification(s));}catch(RuntimeException ignored){}stopForeground(STOP_FOREGROUND_REMOVE);stopSelf();}
    }
    @Override public void onDestroy(){if(instance==this)instance=null;if(wake!=null&&wake.isHeld())wake.release();super.onDestroy();}
}
