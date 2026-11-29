package it.ampy.ampycam;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import java.util.ArrayList;
import java.util.List;

/** Bounded RAM stack. Translation registration, sharpest-reference selection and robust fusion. */
final class MultiFrame {
    static final class Batch {
        final int expected; int received; boolean finished;
        final FrameStore frames;
        String stopReason="complete";
        ImageSaver.Result original;
        Batch(android.content.Context c,int n,long limit){expected=n;frames=new FrameStore(c.getCacheDir(),limit);}
        boolean add(byte[] jpeg){if(jpeg==null||jpeg.length==0){stopReason="empty JPEG";return false;}try{frames.store(jpeg);return true;}catch(java.io.IOException|RuntimeException ex){stopReason="buffer "+ex.getClass().getSimpleName();return false;}}
    }
    static final class Sample {final List<byte[]> frames;final int index;final double x,y;Sample(List<byte[]> frames,int index,double x,double y){this.frames=frames;this.index=index;this.x=x;this.y=y;}byte[] jpeg(){return frames.get(index);}}
    static final class Fused { final List<Sample> samples=new ArrayList<>(); Bitmap bitmap; byte[] reference; int count; boolean superResolved,preCropped; float coverage; int sourceW,sourceH,localAligned,registrationW,registrationH; float phaseDiversity; String engine="legacy"; long cacheMs,decodeMs,registrationMs,accumulateMs; int threads; }
    static Bitmap decode(byte[] jpeg){return decode(jpeg,1f);}
    static Bitmap decode(byte[] jpeg,float zoom){
        BitmapFactory.Options b=new BitmapFactory.Options();b.inJustDecodeBounds=true;
        BitmapFactory.decodeByteArray(jpeg,0,jpeg.length,b);
        int sample=1;while(Math.max(b.outWidth,b.outHeight)/sample>4096)sample*=2;
        if(zoom>=2f&&b.outWidth>0&&b.outHeight>0){
            android.graphics.BitmapRegionDecoder decoder=null;
            try{
                float fraction=Math.min(1f,Math.max(.24f,2.4f/zoom));
                int cw=Math.max(2,Math.round(b.outWidth*fraction)),ch=Math.max(2,Math.round(b.outHeight*fraction));
                int x=(b.outWidth-cw)/2,y=(b.outHeight-ch)/2;
                decoder=android.graphics.BitmapRegionDecoder.newInstance(jpeg,0,jpeg.length,false);
                BitmapFactory.Options opt=new BitmapFactory.Options();opt.inPreferredConfig=Bitmap.Config.ARGB_8888;
                Bitmap out=decoder.decodeRegion(new android.graphics.Rect(x,y,x+cw,y+ch),opt);
                if(out==null)throw new IllegalArgumentException("Region JPEG decode failed");return out;
            }catch(java.io.IOException e){throw new IllegalArgumentException("Region JPEG decode failed",e);}finally{if(decoder!=null)decoder.recycle();}
        }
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
    // Native-pixel gradient matching after the coarse registration. Bounded sampled
    // search (integer then quarter-pixel), robust against mild exposure differences.
    private static double fineCost(int[] a,int[] b,int w,int h,double dx,double dy){
        int margin=(int)Math.ceil(Math.max(Math.abs(dx),Math.abs(dy)))+3;
        int x0=Math.max(margin,w/5),x1=Math.min(w-margin,w-w/5);
        int y0=Math.max(margin,h/5),y1=Math.min(h-margin,h-h/5);
        int step=Math.max(2,Math.min(w,h)/100);double err=0;int n=0;
        for(int y=y0;y<y1;y+=step)for(int x=x0;x<x1;x+=step){
            int k=y*w+x;double xx=x+dx,yy=y+dy;
            double ax=MultiFrame.y(a[k+1])-MultiFrame.y(a[k-1]),ay=MultiFrame.y(a[k+w])-MultiFrame.y(a[k-w]);
            double bx=MultiFrame.y(bilinear(b,w,xx+1,yy))-MultiFrame.y(bilinear(b,w,xx-1,yy));
            double by=MultiFrame.y(bilinear(b,w,xx,yy+1))-MultiFrame.y(bilinear(b,w,xx,yy-1));
            err+=Math.min(40,Math.abs(ax-bx)+Math.abs(ay-by));n++;
        }
        return n==0?Double.POSITIVE_INFINITY:err/n;
    }
    private static double[] refine(int[] a,int[] b,int w,int h,double x,double y){
        double bx=x,by=y,best=fineCost(a,b,w,h,x,y);
        for(double step:new double[]{2,1,.5,.25}){
            double cx=bx,cy=by;
            for(int j=-2;j<=2;j++)for(int i=-2;i<=2;i++){
                double xx=cx+i*step,yy=cy+j*step,c=fineCost(a,b,w,h,xx,yy);
                if(c<best-1e-6){best=c;bx=xx;by=yy;}
            }
        }
        return new double[]{bx,by};
    }
    // Local sampled alignment field; smoothly interpolate neighboring blocks rather than hard seams.
    private static final class LocalField {
        final int cols,rows;final float[] dx,dy;final int block=192;int refined;
        LocalField(int[] a,int[] b,int w,int h,int left,int top,int rw,int rh,double sx,double sy,boolean nativeReg,int threads){
            cols=(rw+block-1)/block+1;rows=(rh+block-1)/block+1;dx=new float[cols*rows];dy=new float[dx.length];
            if(nativeReg&&NativeAafe.available){try{int n=NativeAafe.fieldNative(a,b,w,h,left,top,rw,rh,cols,rows,block,sx,sy,dx,dy,threads,FusionService::checkpoint);if(n>=0){refined=n;return;}}catch(LinkageError ex){android.util.Log.w("AmpyCam3","Native field unavailable",ex);}}
            for(int j=0;j<rows;j++)for(int i=0;i<cols;i++){
                int k=j*cols+i,cx=left+Math.min(rw-1,i*block),cy=top+Math.min(rh-1,j*block);
                double baseline=patchCost(a,b,w,h,cx,cy,sx,sy),best=baseline,bx=sx,by=sy;
                for(double yy:new double[]{-.5,0,.5})for(double xx:new double[]{-.5,0,.5}){
                    double cost=patchCost(a,b,w,h,cx,cy,sx+xx,sy+yy);
                    if(cost<best){best=cost;bx=sx+xx;by=sy+yy;}
                }
                if(Double.isFinite(baseline)&&best<baseline*.92){refined++;}else{bx=sx;by=sy;}
                dx[k]=(float)bx;dy[k]=(float)by;
            }
        }
        float x(int i,int j){return interpolate(dx,i,j);}
        float y(int i,int j){return interpolate(dy,i,j);}
        private float interpolate(float[] a,int x,int y){
            int i=Math.min(cols-2,x/block),j=Math.min(rows-2,y/block),k=j*cols+i;
            float u=(x%block)/(float)block,v=(y%block)/(float)block;
            return (a[k]*(1-u)+a[k+1]*u)*(1-v)+(a[k+cols]*(1-u)+a[k+cols+1]*u)*v;
        }
    }
    private static double patchCost(int[] a,int[] b,int w,int h,int cx,int cy,double sx,double sy){
        double err=0,texture=0;int n=0;
        for(int y=Math.max(2,cy-36);y<Math.min(h-2,cy+37);y+=6)for(int x=Math.max(2,cx-36);x<Math.min(w-2,cx+37);x+=6){
            double xx=x+sx,yy=y+sy;if(xx<2||yy<2||xx>=w-2||yy>=h-2)continue;
            int k=y*w+x;float ax=MultiFrame.y(a[k+1])-MultiFrame.y(a[k-1]),ay=MultiFrame.y(a[k+w])-MultiFrame.y(a[k-w]);
            float bx=MultiFrame.y(bilinear(b,w,xx+1,yy))-MultiFrame.y(bilinear(b,w,xx-1,yy)),by=MultiFrame.y(bilinear(b,w,xx,yy+1))-MultiFrame.y(bilinear(b,w,xx,yy-1));
            err+=Math.min(40,Math.abs(ax-bx)+Math.abs(ay-by));texture+=Math.abs(ax)+Math.abs(ay);n++;
        }
        return n<16||texture/n<4?Double.POSITIVE_INFINITY:err/n;
    }
    // Deposit actual displaced sensor samples onto a 2x lattice; interpolate holes
    // from the robust native-resolution stack, rather than inventing measurements.
    private static final class Drizzle {
        final int w,h,cw,ch,ow,oh,left,top; final int[] ref;
        final float[] red,green,blue,weight; boolean diverse; float coverage;
        Drizzle(int[] p,int w,int h,int cw,int ch){
            this.w=w;this.h=h;this.cw=cw;this.ch=ch;ref=p;ow=cw*2;oh=ch*2;left=(w-cw)/2;top=(h-ch)/2;
            red=new float[ow*oh];green=new float[red.length];blue=new float[red.length];weight=new float[red.length];add(p,0,0);
        }
        void add(int[] src,double sx,double sy){
            if(Math.abs(sx-Math.rint(sx))>.18||Math.abs(sy-Math.rint(sy))>.18)diverse=true;
            int x0=Math.max(0,(int)Math.floor(left+sx)-1),x1=Math.min(w-1,(int)Math.ceil(left+cw+sx));
            int y0=Math.max(0,(int)Math.floor(top+sy)-1),y1=Math.min(h-1,(int)Math.ceil(top+ch+sy));
            for(int y=y0;y<=y1;y++)for(int x=x0;x<=x1;x++){if(x==x0&&(y&31)==0)FusionService.checkpoint();
                double rx=x-sx,ry=y-sy;
                if(rx<0||ry<0||rx>=w-1||ry>=h-1)continue;
                int c=src[y*w+x],a=bilinear(ref,w,rx,ry);float diff=Math.abs(MultiFrame.y(c)-MultiFrame.y(a));
                if(diff>22)continue;
                double hx=(rx-left)*2+.5,hy=(ry-top)*2+.5;
                int ix=(int)Math.floor(hx),iy=(int)Math.floor(hy);
                for(int dy=0;dy<=1;dy++)for(int dx=0;dx<=1;dx++){
                    int xx=ix+dx,yy=iy+dy;if(xx<0||yy<0||xx>=ow||yy>=oh)continue;
                    float wt=(float)(Math.max(0,1-Math.abs(hx-xx))*Math.max(0,1-Math.abs(hy-yy)))/(1+diff/10);
                    int k=yy*ow+xx;red[k]+=(c>>16&255)*wt;green[k]+=(c>>8&255)*wt;blue[k]+=(c&255)*wt;weight[k]+=wt;
                }
            }
        }
        Bitmap finish(int[] merged){
            int[] out=new int[ow*oh];int covered=0;
            for(int y=0;y<oh;y++)for(int x=0;x<ow;x++){
                int k=y*ow+x;double rx=Math.max(0,Math.min(w-1.001,left+(x-.5)/2)),ry=Math.max(0,Math.min(h-1.001,top+(y-.5)/2));
                int base=bilinear(merged,w,rx,ry);
                if(weight[k]>.08f){
                    int actual=0xff000000|Math.round(red[k]/weight[k])<<16|Math.round(green[k]/weight[k])<<8|Math.round(blue[k]/weight[k]);
                    out[k]=blend(base,actual,Math.min(.85f,weight[k]));covered++;
                }else out[k]=base;
            }
            coverage=covered/(float)out.length;return Bitmap.createBitmap(out,ow,oh,Bitmap.Config.ARGB_8888);
        }
    }
    static Fused merge(List<byte[]> frames,float zoom,java.util.function.IntConsumer progress,boolean aafe,boolean nativeAafe,int threads){
        if(frames.isEmpty())throw new IllegalArgumentException("No frames");
        final float originalZoom=zoom;
        final float fraction=zoom>=2f?Math.min(1f,Math.max(.24f,2.4f/zoom)):1f;
        zoom=Math.max(1f,zoom*fraction);
        long decodeMs=0,registrationMs=0,accumulateMs=0,cacheMs=0,stageStart=android.os.SystemClock.elapsedRealtime();
        List<Grid> grids=new ArrayList<>();int best=0;
        for(byte[] jpeg:frames){Bitmap b=decode(jpeg,originalZoom);try{Grid g=grid(b,zoom);grids.add(g);if(g.sharp>grids.get(best).sharp)best=grids.size()-1;}finally{b.recycle();}progress.accept(25*grids.size()/frames.size());}
        Bitmap ref=decode(frames.get(best),originalZoom);int w=ref.getWidth(),h=ref.getHeight();
        int[] pixels=new int[w*h];ref.getPixels(pixels,0,w,0,0,w,h);ref.recycle();
        decodeMs+=android.os.SystemClock.elapsedRealtime()-stageStart;
        // Fuse in the final zoom crop plus a registration margin; retain full frame outside it.
        int rw=Math.min(w,Math.max(64,(int)Math.ceil(w/Math.max(1f,zoom)*1.25f)));
        int rh=Math.min(h,Math.max(64,(int)Math.ceil(h/Math.max(1f,zoom)*1.25f)));
        // At native zoom, cap fusion area memory; use reference elsewhere.
        int left=(w-rw)/2,top=(h-rh)/2;
        int[] merged=pixels.clone(); short[] weights=new short[rw*rh]; java.util.Arrays.fill(weights,(short)256);
        int cw=Math.max(1,Math.round(w/Math.max(1f,zoom))),ch=Math.max(1,Math.round(h/Math.max(1f,zoom)));
        Drizzle sr=Math.max(cw,ch)<=768&&Math.min(cw,ch)>=4?new Drizzle(pixels,w,h,cw,ch):null;
        AafeKernel.Cache cache=null;boolean usedNative=false,usedJava=false;
        if(aafe){stageStart=android.os.SystemClock.elapsedRealtime();Runtime rt=Runtime.getRuntime();long free=rt.maxMemory()-(rt.totalMemory()-rt.freeMemory());boolean edgeCache=free>4L*rw*rh+96L*1024*1024;
            cache=new AafeKernel.Cache(pixels,w,h,left,top,rw,rh,(rw+191)/192+1,192,edgeCache,nativeAafe,threads,FusionService::checkpoint);cacheMs=android.os.SystemClock.elapsedRealtime()-stageStart;}
        Grid a=grids.get(best);int accepted=1,localAligned=0;float phaseDiversity=0;
        List<Sample> samples=new ArrayList<>();samples.add(new Sample(frames,best,0,0));
        float span=Math.min(1f,Math.max(.18f,2.4f/Math.max(1f,zoom)));
        for(int k=0;k<frames.size();k++){
            progress.accept(25+65*k/frames.size());if(k==best)continue;Grid g=grids.get(k);
            if(g.w!=a.w||g.h!=a.h||g.sharp<a.sharp*.55)continue;
            stageStart=android.os.SystemClock.elapsedRealtime();double min=Double.MAX_VALUE;int dx=0,dy=0;
            for(int y=-9;y<=9;y++)for(int x=-9;x<=9;x++){double c=cost(a,g,x,y);if(c<min-1e-8||(Math.abs(c-min)<=1e-8&&x*x+y*y<dx*dx+dy*dy)){min=c;dx=x;dy=y;}}
            if(min>Math.max(7,a.sharp*1.1)||Math.abs(dx)==9||Math.abs(dy)==9)continue;
            double xm=cost(a,g,dx-1,dy),xp=cost(a,g,dx+1,dy),ym=cost(a,g,dx,dy-1),yp=cost(a,g,dx,dy+1);
            double subx=offset(xm,min,xp),suby=offset(ym,min,yp);
            double sx=(dx+subx)*w*span/a.w,sy=(dy+suby)*h*span/a.h;
            registrationMs+=android.os.SystemClock.elapsedRealtime()-stageStart;stageStart=android.os.SystemClock.elapsedRealtime();
            Bitmap b=decode(frames.get(k),originalZoom);try{
                if(b.getWidth()!=w||b.getHeight()!=h)continue;
                int[] src=new int[w*h];b.getPixels(src,0,w,0,0,w,h);int used=0;decodeMs+=android.os.SystemClock.elapsedRealtime()-stageStart;stageStart=android.os.SystemClock.elapsedRealtime();
                double[] refined=null;
                if(nativeAafe&&aafe&&NativeAafe.available){FusionService.checkpoint();try{refined=NativeAafe.refineNative(pixels,src,w,h,sx,sy);}catch(LinkageError ex){android.util.Log.w("AmpyCam3","Native refine unavailable",ex);}}
                if(refined==null)refined=refine(pixels,src,w,h,sx,sy);sx=refined[0];sy=refined[1];
                int tested=0,consistent=0;
                int step=Math.max(1,Math.min(rw,rh)/64);
                for(int j=0;j<rh;j+=step)for(int i=0;i<rw;i+=step){double x=i+left+sx,y=j+top+sy;if(x<0||x>=w-1||y<0||y>=h-1)continue;tested++;if(Math.abs(y(bilinear(src,w,x,y))-y(pixels[(j+top)*w+i+left]))<=24)consistent++;}
                if(tested==0||consistent*2<tested)continue;
                LocalField field=new LocalField(pixels,src,w,h,left,top,rw,rh,sx,sy,aafe&&nativeAafe,threads);localAligned+=field.refined;
                registrationMs+=android.os.SystemClock.elapsedRealtime()-stageStart;stageStart=android.os.SystemClock.elapsedRealtime();
                if(cache!=null){
                    int n=nativeAafe?NativeAafe.merge(cache,src,merged,weights,field.dx,field.dy,field.cols,field.rows,field.block,threads,FusionService::checkpoint):-1;
                    if(n>=0){used=n;usedNative=true;}else{used=AafeKernel.merge(cache,src,merged,weights,field.dx,field.dy,field.cols,field.rows,field.block,threads,FusionService::checkpoint);usedJava=true;}
                }
                else for(int j=0;j<rh;j++)for(int i=0;i<rw;i++){if(i==0&&(j&31)==0)FusionService.checkpoint();
                    double x=i+left+field.x(i,j),y=j+top+field.y(i,j);
                    if(x<0||x>=w-1||y<0||y>=h-1)continue;
                    int c=bilinear(src,w,x,y),at=(j+top)*w+i+left,refc=pixels[at],q=j*rw+i;
                    float diff=Math.abs(y(c)-y(refc));if(diff>24)continue;
                    int count=weights[q]&65535;
                    float weight=1f/(1f+diff/8f);
                    // Preserve reference edge detail rather than averaging misregistered contours.
                    if(i+left>0&&i+left<w-1&&j+top>0&&j+top<h-1){float edge=Math.abs(y(pixels[at+1])-y(pixels[at-1]))+Math.abs(y(pixels[at+w])-y(pixels[at-w]));weight/=1f+edge/35f;}
                    int wt=Math.max(1,Math.round(256*weight));merged[at]=blend(merged[at],c,wt/(float)(count+wt));
                    weights[q]=(short)Math.min(65535,count+wt);used++;
                }
                accumulateMs+=android.os.SystemClock.elapsedRealtime()-stageStart;
                if(used>=Math.max(1,rw*rh/4)){accepted++;samples.add(new Sample(frames,k,sx,sy));phaseDiversity+=Math.max(Math.abs(sx-Math.rint(sx)),Math.abs(sy-Math.rint(sy)));if(sr!=null)sr.add(src,sx,sy);}
            }finally{b.recycle();}
        }
        progress.accept(94);Fused out=new Fused();out.reference=frames.get(best);out.samples.addAll(samples);out.count=accepted;out.sourceW=cw;out.sourceH=ch;out.registrationW=w;out.registrationH=h;out.localAligned=localAligned;out.phaseDiversity=phaseDiversity/Math.max(1,accepted-1);
        if(sr!=null&&accepted>=2&&sr.diverse){out.bitmap=sr.finish(merged);out.superResolved=true;out.coverage=sr.coverage;}
        else out.bitmap=Bitmap.createBitmap(merged,(h-ch)/2*w+(w-cw)/2,w,cw,ch,Bitmap.Config.ARGB_8888);
        out.preCropped=true;out.engine=cache==null?"legacy":(usedNative?(usedJava?"AAFE mixed Rust/Java":"AAFE Rust NEON"):"AAFE Java")+(cache.edge!=null?(cache.nativeEdge?" Rust edge cache":" Java edge cache"):" low-memory");out.cacheMs=cacheMs;out.decodeMs=decodeMs;out.registrationMs=registrationMs;out.accumulateMs=accumulateMs;out.threads=cache==null?1:threads;
        progress.accept(100);return out;
    }
}
