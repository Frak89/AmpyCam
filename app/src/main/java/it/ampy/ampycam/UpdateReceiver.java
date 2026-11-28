package it.ampy.ampycam;

import android.app.*;
import android.content.*;
import android.content.pm.PackageInstaller;
import android.os.Build;

/** Receives the OS install result. Never bypass a confirmation required by Android. */
public final class UpdateReceiver extends BroadcastReceiver {
    @Override public void onReceive(Context c,Intent i){
        if(!"it.ampy.ampycam2.UPDATE_RESULT".equals(i.getAction()))return;
        int status=i.getIntExtra(PackageInstaller.EXTRA_STATUS,PackageInstaller.STATUS_FAILURE);
        CamPrefs prefs=CamPrefs.get(c);
        NotificationManager nm=c.getSystemService(NotificationManager.class);
        String channel="ampy_updates";
        nm.createNotificationChannel(new NotificationChannel(channel,"AmpyCam2 Updates",NotificationManager.IMPORTANCE_DEFAULT));
        Notification.Builder n=new Notification.Builder(c,channel).setSmallIcon(android.R.drawable.stat_sys_download_done).setContentTitle("AmpyCam2 · aggiornamento").setAutoCancel(true);
        if(status==PackageInstaller.STATUS_PENDING_USER_ACTION){
            Intent confirm=Build.VERSION.SDK_INT>=33?i.getParcelableExtra(Intent.EXTRA_INTENT,Intent.class):i.getParcelableExtra(Intent.EXTRA_INTENT);
            if(confirm==null)return;
            prefs.put("installAttemptTime",System.currentTimeMillis());
            PendingIntent action=PendingIntent.getActivity(c,889,confirm,PendingIntent.FLAG_UPDATE_CURRENT|PendingIntent.FLAG_IMMUTABLE);
            n.setContentText("Android richiede conferma · tocca per installare").setContentIntent(action);
        }else if(status==PackageInstaller.STATUS_SUCCESS){n.setContentText("Aggiornamento installato");prefs.put("installAttemptTime",0L);}
        else{n.setContentText("Installazione non riuscita: "+i.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE));prefs.put("installAttemptTime",System.currentTimeMillis());}
        try{nm.notify(889,n.build());}catch(RuntimeException ignored){}
    }
}
