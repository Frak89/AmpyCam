package it.ampy.ampycam;

import android.app.*;
import android.content.*;
import android.content.pm.ServiceInfo;
import android.os.*;
import java.util.*;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Bounded queue of explicitly captured photo jobs. Original is published before enqueue.
 * Captures can continue while one worker processes a prior job. No process-death recovery. */
public final class FusionService extends Service {
    private static final String CHANNEL="ampy_fusion",TAG="AmpyFusion";
    private static final int RUNNING=681,COMPLETE=682,MAX_JOBS=4;
    private static final ExecutorService WORK=Executors.newSingleThreadExecutor();
    private static final Handler MAIN=new Handler(Looper.getMainLooper());
    private static final LinkedHashMap<Long,Job> JOBS=new LinkedHashMap<>();
    private static final ThreadLocal<Job> ACTIVE=new ThreadLocal<>();
    private static volatile FusionService instance;
    private PowerManager.WakeLock wake;
    private long notifiedAt;
    static final class Status {
        final long id;final int percent;final String stage;final boolean busy;final ImageSaver.Result result;
        Status(long id,int p,String stage,boolean busy,ImageSaver.Result result){this.id=id;percent=p;this.stage=stage;this.busy=busy;this.result=result;}
    }
    static final class Cancelled extends RuntimeException {Cancelled(){super("Cancelled by user");}}
    private static final class Job {
        final long id;volatile boolean paused,cancelled,submitted;Status state;
        Job(long id,int n){this.id=id;state=new Status(id,0,"ACQUISIZIONE 0/"+n,true,null);}
    }
    static volatile Status status;
    private static Job current;
    static synchronized boolean isBusy(){return !JOBS.isEmpty();}
    static synchronized boolean hasSpace(){return JOBS.size()<MAX_JOBS;}
    static synchronized int waiting(){return Math.max(0,JOBS.size()-(current==null?0:1));}
    static synchronized void begin(Context c,long id,int count){
        if(!hasSpace())throw new IllegalStateException("Fusion queue full");
        Job j=new Job(id,count);JOBS.put(id,j);if(current==null)status=j.state;
        try{c.startForegroundService(new Intent(c,FusionService.class).putExtra("job",id));}
        catch(RuntimeException e){android.util.Log.w(TAG,"Foreground start unavailable",e);}
        refresh();
    }
    private static void refresh(){MAIN.post(()->{FusionService svc=instance;if(svc!=null)svc.render();});}
    private static synchronized void update(long id,int percent,String stage,boolean busy,ImageSaver.Result result){
        Job j=JOBS.get(id);if(j==null)return;
        Status s=j.state;
        String display=j.cancelled&&busy?"ANNULLAMENTO…":j.paused&&busy?"PAUSA · "+stage:stage;
        j.state=new Status(id,Math.max(s.percent,percent),display,busy,result!=null?result:s.result);
        if(current==j||current==null)status=j.state;
        refresh();
    }
    static void captureProgress(Context c,long id,int done,int total){update(id,Math.min(24,24*done/Math.max(1,total)),"ACQUISIZIONE "+done+"/"+total,true,null);}
    static synchronized void submit(Context c,long id,MultiFrame.Batch batch,ImageSaver.Opts o,int fileNo){
        Job j=JOBS.get(id);if(j==null||j.submitted)throw new IllegalStateException("Fusion job unavailable");
        j.submitted=true;Context app=c.getApplicationContext();
        update(id,24,"IN CODA",true,batch.original);
        WORK.execute(()->{
            synchronized(FusionService.class){current=j;status=j.state;}
            ACTIVE.set(j);ImageSaver.Result result=batch.original;
            try{
                checkpoint();o.progress=p->update(id,p,phase(p),true,null);
                update(id,25,"ALLINEAMENTO",true,null);
                result=ImageSaver.saveFusion(app,batch,o,fileNo,b->update(id,70,b.status,true,b));
                checkpoint();
                boolean fallback=result.name!=null&&result.name.startsWith("ORIG_")||result.status!=null&&result.status.contains("BASE SALVA");
                update(id,fallback?Math.min(99,j.state.percent):100,result.status,false,result);
            }catch(Cancelled ex){update(id,0,"ANNULLATO · FILE GIÀ SALVATI CONSERVATI",false,j.state.result!=null?j.state.result:result);}
            catch(Exception|OutOfMemoryError e){android.util.Log.e(TAG,"Fusion",e);update(id,0,"ERRORE · "+e.getClass().getSimpleName(),false,j.state.result!=null?j.state.result:result);}
            finally{o.progress=null;ACTIVE.remove();batch.frames.clear();finish(j);}
        });
    }
    private static synchronized void finish(Job j){
        JOBS.remove(j.id);if(current==j)current=null;
        if(!JOBS.isEmpty()){Job next=JOBS.values().iterator().next();status=next.state;}
        else status=j.state;
        refresh();
    }
    static synchronized void fail(Context c,long id,String msg,ImageSaver.Result original){Job j=JOBS.get(id);if(j!=null){update(id,0,msg,false,original);finish(j);}}
    static void checkpoint(){
        Job j=ACTIVE.get();if(j==null)return;
        synchronized(j){while(j.paused&&!j.cancelled){try{j.wait();}catch(InterruptedException ex){Thread.currentThread().interrupt();throw new Cancelled();}}if(j.cancelled)throw new Cancelled();}
    }
    private static synchronized void control(long id,String action){
        Job j=JOBS.get(id);if(j==null||!j.submitted)return;
        synchronized(j){if("cancel".equals(action)){j.cancelled=true;j.paused=false;}else if("pause".equals(action))j.paused=true;else if("resume".equals(action))j.paused=false;j.notifyAll();}
        update(id,j.state.percent,j.cancelled?"ANNULLAMENTO…":j.paused?"PAUSA MANUALE":"RIPRESA",true,null);
    }
    static void showControls(Activity a){
        final ArrayList<Job> jobs;
        synchronized(FusionService.class){jobs=new ArrayList<>(JOBS.values());}
        if(jobs.isEmpty()){new AlertDialog.Builder(a).setMessage("Nessuna elaborazione in coda").setPositiveButton("OK",null).show();return;}
        String[] names=new String[jobs.size()];for(int i=0;i<names.length;i++){Job j=jobs.get(i);names[i]="Job "+(i+1)+" · "+j.state.percent+"% · "+j.state.stage;}
        new AlertDialog.Builder(a).setTitle("Fusion · "+jobs.size()+" lavori").setItems(names,(d,i)->{
            Job j=jobs.get(i);if(!j.submitted){new AlertDialog.Builder(a).setMessage("Acquisizione in corso. Controlli disponibili al termine della raffica.").setPositiveButton("OK",null).show();return;}
            new AlertDialog.Builder(a).setTitle("Elaborazione "+(i+1)).setItems(new String[]{j.paused?"Riprendi":"Pausa","Annulla (conserva originali)"},(x,k)->{
                if(k==0)control(j.id,j.paused?"resume":"pause");
                else new AlertDialog.Builder(a).setMessage("Annullare questo lavoro? I file già salvati restano disponibili.").setPositiveButton("Annulla lavoro",(y,z)->control(j.id,"cancel")).setNegativeButton("Indietro",null).show();
            }).show();
        }).setNegativeButton("Chiudi",null).show();
    }
    private static String phase(int p){return p<40?"ALLINEAMENTO":p<61?"FUSIONE":p<70?"SALVATAGGIO BASE":p<88?"RESTAURO IA":p<94?"VULKAN / CPU":p<97?"CODIFICA JPEG":"SALVATAGGIO FINALE";}
    @Override public IBinder onBind(Intent intent){return null;}
    @Override public int onStartCommand(Intent intent,int flags,int startId){
        instance=this;
        if(intent!=null&&intent.getAction()!=null)control(intent.getLongExtra("job",-1),intent.getAction());
        NotificationManager nm=getSystemService(NotificationManager.class);
        nm.createNotificationChannel(new NotificationChannel(CHANNEL,"AmpyCam3 Native Fusion",NotificationManager.IMPORTANCE_LOW));
        Status s=status;
        try{
            Notification n=notification(s);
            if(Build.VERSION.SDK_INT>=35)startForeground(RUNNING,n,ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROCESSING);else startForeground(RUNNING,n);
            if(isBusy()){PowerManager pm=getSystemService(PowerManager.class);if(wake==null){wake=pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK,"AmpyCam3 Native:Fusion");wake.setReferenceCounted(false);}if(!wake.isHeld())wake.acquire(30*60*1000L);}
            render();
        }catch(RuntimeException e){android.util.Log.w(TAG,"Foreground unavailable",e);stopSelf();}
        return START_NOT_STICKY;
    }
    private PendingIntent action(long id,String name,int code){
        return PendingIntent.getService(this,code,new Intent(this,FusionService.class).setAction(name).putExtra("job",id),PendingIntent.FLAG_IMMUTABLE|PendingIntent.FLAG_UPDATE_CURRENT);
    }
    private Notification notification(Status s){
        Intent open=new Intent(this,CameraActivity.class);
        PendingIntent pi=PendingIntent.getActivity(this,0,open,PendingIntent.FLAG_IMMUTABLE|PendingIntent.FLAG_UPDATE_CURRENT);
        boolean running=isBusy();
        Notification.Builder b=new Notification.Builder(this,CHANNEL).setSmallIcon(android.R.drawable.ic_menu_camera).setContentTitle("AmpyCam3 Native · Fusion").setContentText(s==null?"Preparazione":s.percent+"% · "+s.stage+" · coda "+waiting()).setContentIntent(pi).setOnlyAlertOnce(true).setOngoing(running).setAutoCancel(!running);
        if(running&&s!=null){b.setProgress(100,s.percent,false);Job j; synchronized(FusionService.class){j=JOBS.get(s.id);}
            if(j!=null&&j.submitted){b.addAction(0,j.paused?"Riprendi":"Pausa",action(j.id,j.paused?"resume":"pause",1));b.addAction(0,"Annulla",action(j.id,"cancel",2));}}
        return b.build();
    }
    private void render(){
        Status s=status;if(s==null){stopForeground(STOP_FOREGROUND_REMOVE);stopSelf();return;}
        NotificationManager nm=getSystemService(NotificationManager.class);
        if(isBusy()){try{nm.notify(RUNNING,notification(s));}catch(RuntimeException ignored){}}
        else {try{nm.notify(COMPLETE,notification(s));}catch(RuntimeException ignored){}stopForeground(STOP_FOREGROUND_REMOVE);stopSelf();}
    }
    @Override public void onDestroy(){if(instance==this)instance=null;if(wake!=null&&wake.isHeld())wake.release();super.onDestroy();}
}
