package it.ampy.ampycam;
/** Native kernel is optional at runtime. Fallback only before any mutation. */
final class NativeAafe {
    static final boolean available;
    static {boolean ok=false;try{System.loadLibrary("ampy_aafe");ok=true;}catch(LinkageError|SecurityException ignored){}available=ok;}
    static native boolean edgeNative(int[] ref,float[] dst,int w,int h,int left,int top,int rw,int rh,int threads,Runnable checkpoint);
    static native boolean opticalNative(int[] src,int[] dst,int w,int h,int iso,int threads,Runnable checkpoint);
    static native double[] refineNative(int[] a,int[] b,int w,int h,double x,double y);
    static native int fieldNative(int[] a,int[] b,int w,int h,int left,int top,int rw,int rh,int cols,int rows,int block,double sx,double sy,float[] dx,float[] dy,int threads,Runnable checkpoint);
    private static native int accumulate(int[] ref,int[] src,int[] merged,short[] weights,
        int w,int h,int left,int top,int rw,int rh,int[] ix,float[] u,float[] edge,
        float[] dx,float[] dy,int cols,int rows,int block,int threads,Runnable checkpoint);
    static int merge(AafeKernel.Cache c,int[] src,int[] merged,short[] weights,float[] dx,float[] dy,int cols,int rows,int block,int threads,Runnable checkpoint){
        if(!available)return -1;
        return accumulate(c.ref,src,merged,weights,c.w,c.h,c.left,c.top,c.rw,c.rh,c.ix,c.u,c.edge,dx,dy,cols,rows,block,threads,checkpoint);
    }
}
