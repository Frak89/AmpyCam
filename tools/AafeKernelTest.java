package it.ampy.ampycam;
import java.util.*;
public final class AafeKernelTest {
    static float y(int c){return (77*(c>>16&255)+150*(c>>8&255)+29*(c&255))/256f;}
    static int blend(int a,int b,float t){int result=0xff000000;for(int s=0;s<=16;s+=8)result|=Math.round((a>>s&255)*(1-t)+(b>>s&255)*t)<<s;return result;}
    static int sample(int[] a,int w,double x,double y){int ix=(int)x,iy=(int)y,k=iy*w+ix;float fx=(float)(x-ix),fy=(float)(y-iy);return blend(blend(a[k],a[k+1],fx),blend(a[k+w],a[k+w+1],fx),fy);}
    static float interp(float[] a,int cols,int rows,int block,int x,int y){int i=Math.min(cols-2,x/block),j=Math.min(rows-2,y/block),k=j*cols+i;float u=(x%block)/(float)block,v=(y%block)/(float)block;return (a[k]*(1-u)+a[k+1]*u)*(1-v)+(a[k+cols]*(1-u)+a[k+cols+1]*u)*v;}
    static int legacy(int[] ref,int[] src,int[] merged,short[] weights,int w,int h,int left,int top,int rw,int rh,float[] dx,float[] dy,int cols,int rows,int block){
        int used=0;for(int j=0;j<rh;j++)for(int i=0;i<rw;i++){
            double x=i+left+interp(dx,cols,rows,block,i,j),yy=j+top+interp(dy,cols,rows,block,i,j);
            if(x<0||x>=w-1||yy<0||yy>=h-1)continue;
            int c=sample(src,w,x,yy),at=(j+top)*w+i+left,q=j*rw+i;float diff=Math.abs(y(c)-y(ref[at]));if(diff>24)continue;
            int count=weights[q]&65535;float weight=1f/(1f+diff/8f);
            if(i+left>0&&i+left<w-1&&j+top>0&&j+top<h-1){float e=Math.abs(y(ref[at+1])-y(ref[at-1]))+Math.abs(y(ref[at+w])-y(ref[at-w]));weight/=1f+e/35f;}
            int wt=Math.max(1,Math.round(256*weight));merged[at]=blend(merged[at],c,wt/(float)(count+wt));weights[q]=(short)Math.min(65535,count+wt);used++;
        }return used;
    }
    public static void main(String[] args){
        Random r=new Random(2026);long total=0,nativeTotal=0;
        for(int test=0;test<8;test++){
            int w=401+test,h=337+test,rw=w-2*(test%3),rh=h-2*(test%2),left=(w-rw)/2,top=(h-rh)/2,block=192,cols=(rw+block-1)/block+1,rows=(rh+block-1)/block+1;
            int[] ref=new int[w*h],src=new int[w*h];for(int i=0;i<ref.length;i++){int v=r.nextInt(256);int a=(test%2==0?v:r.nextInt(256)),b=(test%2==0?v:r.nextInt(256));ref[i]=0xff000000|v<<16|a<<8|b;int n=Math.max(0,Math.min(255,v+r.nextInt(41)-20)),na=Math.max(0,Math.min(255,a+r.nextInt(41)-20)),nb=Math.max(0,Math.min(255,b+r.nextInt(41)-20));src[i]=0xff000000|n<<16|na<<8|nb;}
            float[] dx=new float[cols*rows],dy=new float[dx.length];for(int i=0;i<dx.length;i++){dx[i]=r.nextFloat()*3-1.5f;dy[i]=r.nextFloat()*3-1.5f;}
            int[] expected=ref.clone();short[] ew=new short[rw*rh];Arrays.fill(ew,(short)256);int count=legacy(ref,src,expected,ew,w,h,left,top,rw,rh,dx,dy,cols,rows,block);
            for(boolean cache:new boolean[]{false,true})for(int threads:new int[]{1,3,6}){
                int[] actual=ref.clone();short[] aw=new short[rw*rh];Arrays.fill(aw,(short)256);
                AafeKernel.Cache c=new AafeKernel.Cache(ref,w,h,left,top,rw,rh,cols,block,cache,()->{});
                int n=AafeKernel.merge(c,src,actual,aw,dx,dy,cols,rows,block,threads,()->{});
                if(n!=count||!Arrays.equals(expected,actual)||!Arrays.equals(ew,aw))throw new AssertionError("AAFE mismatch case "+test+" cache="+cache+" threads="+threads);
                total+=rw*(long)rh;
                if(!NativeAafe.available)throw new AssertionError("Native library not loaded");
                int[] nativePixels=ref.clone();short[] nw=new short[rw*rh];Arrays.fill(nw,(short)256);
                int nc=NativeAafe.merge(c,src,nativePixels,nw,dx,dy,cols,rows,block,threads,()->{});
                if(nc!=count||!Arrays.equals(expected,nativePixels)||!Arrays.equals(ew,nw))throw new AssertionError("Native mismatch case "+test+" cache="+cache+" threads="+threads);
                nativeTotal+=rw*(long)rh;
            }
        }
        System.out.println("AAFE pixel/weight equivalence PASS: "+total+" compared pixel positions");
        System.out.println("Native JNI exact pixel/weight equivalence PASS: "+nativeTotal+" compared positions");
    }
}
