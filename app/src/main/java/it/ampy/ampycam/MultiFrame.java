package it.ampy.ampycam;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import java.util.ArrayList;
import java.util.List;

/** Bounded RAM stack. Translation registration, sharpest-reference selection and robust fusion. */
final class MultiFrame {
    static final class Batch {
        final int expected; int received; boolean finished; long bytes;
        final List<byte[]> frames=new ArrayList<>();
        ImageSaver.Result original;
        Batch(int n){expected=n;}
        void add(byte[] jpeg){if(jpeg!=null&&jpeg.length>0&&(frames.isEmpty()||bytes+jpeg.length<=64L*1024*1024)){frames.add(jpeg);bytes+=jpeg.length;}}
    }
    static final class Fused { Bitmap bitmap; byte[] reference; int count; }
    static Bitmap decode(byte[] jpeg){
        BitmapFactory.Options b=new BitmapFactory.Options();b.inJustDecodeBounds=true;
        BitmapFactory.decodeByteArray(jpeg,0,jpeg.length,b);
        int sample=1;while(Math.max(b.outWidth,b.outHeight)/sample>4096)sample*=2;
        b.inJustDecodeBounds=false;b.inSampleSize=sample;b.inPreferredConfig=Bitmap.Config.ARGB_8888;
        Bitmap out=BitmapFactory.decodeByteArray(jpeg,0,jpeg.length,b);
        if(out==null)throw new IllegalArgumentException("Invalid JPEG");return out;
    }
    static float y(int c){return (77*(c>>16&255)+150*(c>>8&255)+29*(c&255))/256f;}
    static final class Grid { int w,h; float[] y; double sharp; }
    static Grid grid(Bitmap b,float zoom){
        // Analyze a central region larger than the final crop, preserving context for registration.
        int w=b.getWidth(),h=b.getHeight();
        float span=Math.min(1f,Math.max(.18f,2.4f/Math.max(1f,zoom)));
        int cw=Math.max(2,Math.round(w*span)),ch=Math.max(2,Math.round(h*span));
        Bitmap crop=Bitmap.createBitmap(b,(w-cw)/2,(h-ch)/2,cw,ch);
        int gw=Math.max(2,Math.round(160f*cw/Math.max(cw,ch))),gh=Math.max(2,Math.round(160f*ch/Math.max(cw,ch)));
        Bitmap small=Bitmap.createScaledBitmap(crop,gw,gh,true);
        int[] a=new int[gw*gh];small.getPixels(a,0,gw,0,0,gw,gh);
        if(small!=crop)small.recycle();if(crop!=b)crop.recycle();
        Grid g=new Grid();g.w=gw;g.h=gh;g.y=new float[a.length];
        for(int i=0;i<a.length;i++)g.y[i]=y(a[i]);
        for(int j=1;j<gh-1;j++)for(int i=1;i<gw-1;i++){int k=j*gw+i;g.sharp+=Math.abs(4*g.y[k]-g.y[k-1]-g.y[k+1]-g.y[k-gw]-g.y[k+gw]);}
        g.sharp/=Math.max(1,(gw-2)*(gh-2));return g;
    }
    static double cost(Grid a,Grid b,int dx,int dy){
        double e=0;int n=0;
        for(int j=12;j<a.h-12;j+=2)for(int i=12;i<a.w-12;i+=2){
            int k=j*a.w+i,l=(j+dy)*b.w+i+dx;
            float ax=a.y[k+1]-a.y[k-1],ay=a.y[k+a.w]-a.y[k-a.w];
            float bx=b.y[l+1]-b.y[l-1],by=b.y[l+b.w]-b.y[l-b.w];
            e+=Math.abs(ax-bx)+Math.abs(ay-by);n++;
        }
        return n==0?Double.MAX_VALUE:e/n;
    }
    private static double offset(double a,double b,double c){double d=a-2*b+c;return d>1e-6?Math.max(-.5,Math.min(.5,.5*(a-c)/d)):0;}
    static int blend(int a,int b,float t){
        int result=0xff000000;
        for(int shift=0;shift<=16;shift+=8)result|=Math.round((a>>shift&255)*(1-t)+(b>>shift&255)*t)<<shift;
        return result;
    }
    private static int bilinear(int[] a,int w,double x,double y){
        int ix=(int)x,iy=(int)y,k=iy*w+ix;float fx=(float)(x-ix),fy=(float)(y-iy);
        return blend(blend(a[k],a[k+1],fx),blend(a[k+w],a[k+w+1],fx),fy);
    }
    static Fused merge(List<byte[]> frames,float zoom){
        if(frames.isEmpty())throw new IllegalArgumentException("No frames");
        List<Grid> grids=new ArrayList<>();int best=0;
        for(byte[] jpeg:frames){Bitmap b=decode(jpeg);try{Grid g=grid(b,zoom);grids.add(g);if(g.sharp>grids.get(best).sharp)best=grids.size()-1;}finally{b.recycle();}}
        Bitmap ref=decode(frames.get(best));int w=ref.getWidth(),h=ref.getHeight();
        int[] pixels=new int[w*h];ref.getPixels(pixels,0,w,0,0,w,h);ref.recycle();
        // Fuse in the final zoom crop plus a registration margin; retain full frame outside it.
        int rw=Math.min(w,Math.max(64,(int)Math.ceil(w/Math.max(1f,zoom)*1.25f)));
        int rh=Math.min(h,Math.max(64,(int)Math.ceil(h/Math.max(1f,zoom)*1.25f)));
        // At native zoom, cap fusion area memory; use reference elsewhere.
        int left=(w-rw)/2,top=(h-rh)/2;
        int[] merged=pixels.clone(); byte[] weights=new byte[rw*rh]; java.util.Arrays.fill(weights,(byte)1);
        Grid a=grids.get(best);int accepted=1;
        float span=Math.min(1f,Math.max(.18f,2.4f/Math.max(1f,zoom)));
        for(int k=0;k<frames.size();k++){
            if(k==best)continue;Grid g=grids.get(k);
            if(g.w!=a.w||g.h!=a.h||g.sharp<a.sharp*.55)continue;
            double min=Double.MAX_VALUE;int dx=0,dy=0;
            for(int y=-9;y<=9;y++)for(int x=-9;x<=9;x++){double c=cost(a,g,x,y);if(c<min){min=c;dx=x;dy=y;}}
            if(min>Math.max(7,a.sharp*1.1)||Math.abs(dx)==9||Math.abs(dy)==9)continue;
            double xm=cost(a,g,dx-1,dy),xp=cost(a,g,dx+1,dy),ym=cost(a,g,dx,dy-1),yp=cost(a,g,dx,dy+1);
            double subx=offset(xm,min,xp),suby=offset(ym,min,yp);
            double sx=(dx+subx)*w*span/a.w,sy=(dy+suby)*h*span/a.h;
            Bitmap b=decode(frames.get(k));try{
                if(b.getWidth()!=w||b.getHeight()!=h)continue;
                int[] src=new int[w*h];b.getPixels(src,0,w,0,0,w,h);accepted++;
                for(int j=0;j<rh;j++)for(int i=0;i<rw;i++){
                    double x=i+left+sx,y=j+top+sy;
                    if(x<0||x>=w-1||y<0||y>=h-1)continue;
                    int c=bilinear(src,w,x,y),at=(j+top)*w+i+left,refc=pixels[at],q=j*rw+i;
                    float diff=Math.abs(y(c)-y(refc));if(diff>24)continue;
                    int count=weights[q]&255;
                    float weight=1f/(1f+diff/8f);
                    merged[at]=blend(merged[at],c,weight/(count+weight));
                    weights[q]=(byte)(count+1);
                }
            }finally{b.recycle();}
        }
        Fused out=new Fused();out.bitmap=Bitmap.createBitmap(merged,w,h,Bitmap.Config.ARGB_8888);out.reference=frames.get(best);out.count=accepted;return out;
    }
}
