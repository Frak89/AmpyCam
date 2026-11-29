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
    static float oy(int c){return .299f*(c>>16&255)+.587f*(c>>8&255)+.114f*(c&255);}
    static int cl(float v){return Math.max(0,Math.min(255,Math.round(v)));}
    static int optical(int[] a,int w,int h,int i,int j,int iso){
        int at=j*w+i,center=a[at];if(i==0||j==0||i==w-1||j==h-1)return center;
        int[] q={a[at-w],a[at+w],a[at-1],a[at+1]};
        float l=oy(center),l1=oy(q[0]),l2=oy(q[1]),l3=oy(q[2]),l4=oy(q[3]);
        float d=l-(l1+l2+l3+l4)*.25f,edge=Math.max(Math.abs(l1-l2),Math.abs(l3-l4));
        float strength=iso>=1600?.16f:iso>=800?.22f:.30f,chroma=iso>=800?.36f:.16f;
        float add=(edge>5&&Math.abs(d)>1.4f)?Math.max(-5,Math.min(5,d*strength)):0;
        float r=center>>16&255,g=center>>8&255,b=center&255,rr=0,gg=0,bb=0,sum=0;
        for(int p:q){float pl=oy(p),wt=Math.max(0,1-Math.abs(pl-l)/12f);rr+=((p>>16&255)-pl)*wt;gg+=((p>>8&255)-pl)*wt;bb+=((p&255)-pl)*wt;sum+=wt;}
        if(sum>.25f){r+=chroma*(rr/sum-(r-l));g+=chroma*(gg/sum-(g-l));b+=chroma*(bb/sum-(b-l));}
        return 0xff000000|cl(r+add)<<16|cl(g+add)<<8|cl(b+add);
    }
    static void filters(){
        Random r=new Random(20261129);long count=0;
        for(int h:new int[]{2,3,65,193,385}){
            int w=129;int[] a=new int[w*h];
            for(int i=0;i<a.length;i++){int v=r.nextInt(256);a[i]=0xff000000|v<<16|Math.max(0,Math.min(255,v+r.nextInt(17)-8))<<8|Math.max(0,Math.min(255,v+r.nextInt(17)-8));}
            float[] edge=new float[a.length];
            if(!NativeAafe.edgeNative(a,edge,w,h,0,0,w,h,6,()->{}))throw new AssertionError("Native edge failed");
            AafeKernel.Cache cache=new AafeKernel.Cache(a,w,h,0,0,w,h,(w+191)/192+1,192,true,()->{});
            if(!Arrays.equals(cache.edge,edge))throw new AssertionError("Edge cache mismatch");
            for(int iso:new int[]{84,900,1800}){
                int[] out=new int[a.length];
                for(int y=0;y<h;y+=192){
                    int end=Math.min(h,y+192),start=Math.max(0,y-1),stop=Math.min(h,end+1);
                    int[] s=Arrays.copyOfRange(a,start*w,stop*w),d=new int[s.length];
                    if(!NativeAafe.opticalNative(s,d,w,stop-start,iso,6,()->{}))throw new AssertionError("Optical stripe failed");
                    System.arraycopy(d,(y-start)*w,out,y*w,(end-y)*w);
                }
                for(int j=0;j<h;j++)for(int i=0;i<w;i++)if(out[j*w+i]!=optical(a,w,h,i,j,iso))throw new AssertionError("Optical mismatch h="+h+" x="+i+" y="+j+" ISO="+iso);
                count+=a.length;
            }
        }
        System.out.println("Rust edge cache and optical stripe equivalence PASS: "+count+" optical pixels");
    }
    public static void main(String[] args){
        if(args.length>0&&args[0].equals("filters")){filters();return;}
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
