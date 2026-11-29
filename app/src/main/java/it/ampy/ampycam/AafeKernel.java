package it.ampy.ampycam;

import java.util.ArrayList;
import java.util.concurrent.*;

/** AAFE v1: shared reference edge cache, separable motion interpolation and
 * deterministic parallel row bands. No change in fusion weights or sample count. */
final class AafeKernel {
    static float y(int c){return (77*(c>>16&255)+150*(c>>8&255)+29*(c&255))/256f;}
    static int blend(int a,int b,float t){
        float s=1-t;
        return 0xff000000|Math.round((a>>16&255)*s+(b>>16&255)*t)<<16|
            Math.round((a>>8&255)*s+(b>>8&255)*t)<<8|Math.round((a&255)*s+(b&255)*t);
    }
    static int sample(int[] a,int w,double x,double y){
        int ix=(int)x,iy=(int)y,k=iy*w+ix;float fx=(float)(x-ix),fy=(float)(y-iy);
        return blend(blend(a[k],a[k+1],fx),blend(a[k+w],a[k+w+1],fx),fy);
    }
    static final class Cache {
        final int w,h,left,top,rw,rh;final int[] ref,ix;final float[] u;
        final float[] edge;final boolean nativeEdge;
        Cache(int[] ref,int w,int h,int left,int top,int rw,int rh,int cols,int block,boolean cacheEdges,Runnable checkpoint){
            this(ref,w,h,left,top,rw,rh,cols,block,cacheEdges,false,1,checkpoint);
        }
        Cache(int[] ref,int w,int h,int left,int top,int rw,int rh,int cols,int block,boolean cacheEdges,boolean nativeCache,int threads,Runnable checkpoint){
            this.ref=ref;this.w=w;this.h=h;this.left=left;this.top=top;this.rw=rw;this.rh=rh;
            ix=new int[rw];u=new float[rw];
            for(int i=0;i<rw;i++){ix[i]=Math.min(cols-2,i/block);u[i]=(i%block)/(float)block;}
            float[] e=null;boolean nativeDone=false;
            if(cacheEdges){
                try{e=new float[rw*rh];}catch(OutOfMemoryError ignored){}
                if(e!=null&&nativeCache&&NativeAafe.available){try{nativeDone=NativeAafe.edgeNative(ref,e,w,h,left,top,rw,rh,threads,checkpoint);}catch(LinkageError ignored){}}
                if(e!=null&&!nativeDone)for(int j=0;j<rh;j++){
                    if((j&31)==0)checkpoint.run();
                    for(int i=0;i<rw;i++)e[j*rw+i]=edgeFactor(i,j);
                }
            }
            edge=e;nativeEdge=nativeDone;
        }
        float edgeFactor(int i,int j){
            int x=i+left,yy=j+top,at=yy*w+x;
            if(x==0||x==w-1||yy==0||yy==h-1)return 1f;
            float e=Math.abs(y(ref[at+1])-y(ref[at-1]))+Math.abs(y(ref[at+w])-y(ref[at-w]));
            return 1f+e/35f;
        }
    }
    private static int rows(Cache c,int[] src,int[] merged,short[] weights,float[] dx,float[] dy,int cols,int gridRows,int block,int from,int to){
        int used=0;
        for(int j=from;j<to;j++){
            int gj=Math.min(gridRows-2,j/block),grid=gj*cols;float v=(j%block)/(float)block,iv=1-v;
            int at=(j+c.top)*c.w+c.left,q=j*c.rw;
            for(int i=0;i<c.rw;i++,at++,q++){
                int k=grid+c.ix[i];float u=c.u[i],iu=1-u;
                float mx=(dx[k]*iu+dx[k+1]*u)*iv+(dx[k+cols]*iu+dx[k+cols+1]*u)*v;
                float my=(dy[k]*iu+dy[k+1]*u)*iv+(dy[k+cols]*iu+dy[k+cols+1]*u)*v;
                // Keep the original float addition semantics before promotion to double.
                double x=i+c.left+mx,yy=j+c.top+my;
                if(x<0||x>=c.w-1||yy<0||yy>=c.h-1)continue;
                int color=sample(src,c.w,x,yy);float diff=Math.abs(y(color)-y(c.ref[at]));
                if(diff>24)continue;
                int count=weights[q]&65535;
                float weight=1f/(1f+diff/8f);
                weight/=c.edge!=null?c.edge[q]:c.edgeFactor(i,j);
                int wt=Math.max(1,Math.round(256*weight));
                merged[at]=blend(merged[at],color,wt/(float)(count+wt));
                weights[q]=(short)Math.min(65535,count+wt);used++;
            }
        }
        return used;
    }
    static int merge(Cache c,int[] src,int[] merged,short[] weights,float[] dx,float[] dy,int cols,int gridRows,int block,int threads,Runnable checkpoint){
        int used=0;threads=Math.max(1,Math.min(6,threads));
        if(threads==1||c.rh<128){
            for(int j=0;j<c.rh;j+=32){checkpoint.run();used+=rows(c,src,merged,weights,dx,dy,cols,gridRows,block,j,Math.min(c.rh,j+32));}
            return used;
        }
        ExecutorService pool=Executors.newFixedThreadPool(threads);
        try{
            for(int y=0;y<c.rh;y+=32*threads){
                checkpoint.run();
                ArrayList<Callable<Integer>> tasks=new ArrayList<>(threads);
                for(int t=0;t<threads;t++){final int from=y+t*32,to=Math.min(c.rh,from+32);if(from<to)tasks.add(()->rows(c,src,merged,weights,dx,dy,cols,gridRows,block,from,to));}
                for(Future<Integer> f:pool.invokeAll(tasks))used+=f.get();
            }
            return used;
        }catch(InterruptedException e){Thread.currentThread().interrupt();throw new IllegalStateException("Fusion worker interrupted",e);}
        catch(ExecutionException e){throw new IllegalStateException("Fusion worker failed",e.getCause());}
        finally{pool.shutdown();}
    }
}
