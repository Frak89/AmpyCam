#include <jni.h>
#include <algorithm>
#include <cmath>
#include <cstdint>
#include <thread>
#include <vector>
#include <array>
#include <stdexcept>

// Keep Java float operation order, disable FP contraction in build flags.
// No fast-math, approximate weights, or lossy integer quantization.
template<typename A,typename T> struct Array;
#define ARRAY_TYPE(A,T,N) \
template<> struct Array<A,T>{ \
    JNIEnv* e; A a; T* p; jint mode; \
    Array(JNIEnv* env,A arr,jint m=JNI_ABORT):e(env),a(arr),p(arr?env->Get##N##ArrayElements(arr,nullptr):nullptr),mode(m){} \
    ~Array(){if(p)e->Release##N##ArrayElements(a,p,mode);} \
    Array(const Array&)=delete; Array& operator=(const Array&)=delete; \
};
ARRAY_TYPE(jintArray,jint,Int)
ARRAY_TYPE(jshortArray,jshort,Short)
ARRAY_TYPE(jfloatArray,jfloat,Float)
#undef ARRAY_TYPE

static inline unsigned channel(jint c,int s){return (static_cast<uint32_t>(c)>>s)&255u;}
static inline float luminance(jint c){return (77*channel(c,16)+150*channel(c,8)+29*channel(c,0))/256.f;}
static inline unsigned roundPositive(float x){return static_cast<unsigned>(static_cast<double>(x)+0.5);}
static inline jint blend(jint a,jint b,float t){
    float s=1.f-t;
    return static_cast<jint>(0xff000000u |
        (roundPositive(channel(a,16)*s+channel(b,16)*t)<<16) |
        (roundPositive(channel(a,8)*s+channel(b,8)*t)<<8) |
        roundPositive(channel(a,0)*s+channel(b,0)*t));
}
static inline jint sample(const jint* a,int w,double x,double y){
    int ix=static_cast<int>(x),iy=static_cast<int>(y),k=iy*w+ix;
    float fx=static_cast<float>(x-ix),fy=static_cast<float>(y-iy);
    return blend(blend(a[k],a[k+1],fx),blend(a[k+w],a[k+w+1],fx),fy);
}
#ifdef AMPY_RUST
struct Kernel;
extern "C" int ampy_rust_rows(const Kernel*,int,int);
#endif
struct Kernel {
    const jint *ref,*src,*ix;
    jint* merged;
    jshort* weights;
    const jfloat *u,*edge,*dx,*dy;
    int w,h,left,top,rw,rh,cols,gridRows,block;
    float factor(int x,int y,int at) const {
        if(x==0||x==w-1||y==0||y==h-1)return 1.f;
        float e=std::abs(luminance(ref[at+1])-luminance(ref[at-1]))+
                std::abs(luminance(ref[at+w])-luminance(ref[at-w]));
        return 1.f+e/35.f;
    }
    int rows(int from,int to) const {
#ifdef AMPY_RUST
        return ampy_rust_rows(this,from,to);
#else
        int used=0;
        for(int j=from;j<to;j++){
            int gj=std::min(gridRows-2,j/block),grid=gj*cols;
            float v=(j%block)/static_cast<float>(block),iv=1.f-v;
            int at=(j+top)*w+left,q=j*rw;
            for(int i=0;i<rw;i++,at++,q++){
                int k=grid+ix[i];float t=u[i],it=1.f-t;
                float mx=(dx[k]*it+dx[k+1]*t)*iv+(dx[k+cols]*it+dx[k+cols+1]*t)*v;
                float my=(dy[k]*it+dy[k+1]*t)*iv+(dy[k+cols]*it+dy[k+cols+1]*t)*v;
                double x=static_cast<float>(i+left)+mx,yy=static_cast<float>(j+top)+my;
                if(x<0||x>=w-1||yy<0||yy>=h-1)continue;
                jint color=sample(src,w,x,yy);float diff=std::abs(luminance(color)-luminance(ref[at]));
                if(diff>24.f)continue;
                int count=static_cast<uint16_t>(weights[q]);
                float weight=1.f/(1.f+diff/8.f);weight/=edge?edge[q]:factor(i+left,j+top,at);
                int wt=std::max(1,static_cast<int>(roundPositive(256.f*weight)));
                merged[at]=blend(merged[at],color,wt/static_cast<float>(count+wt));
                weights[q]=static_cast<jshort>(std::min(65535,count+wt));used++;
            }
        }
        return used;
#endif
    }
};
static void fail(JNIEnv* env,const char* msg){
    if(!env->ExceptionCheck()){jclass c=env->FindClass("java/lang/IllegalStateException");if(c)env->ThrowNew(c,msg);}
}
extern "C" JNIEXPORT jint JNICALL Java_it_ampy_ampycam_NativeAafe_accumulate(
    JNIEnv* e,jclass,jintArray ref,jintArray src,jintArray merged,jshortArray weights,
    jint w,jint h,jint left,jint top,jint rw,jint rh,jintArray ix,jfloatArray u,jfloatArray edge,
    jfloatArray dx,jfloatArray dy,jint cols,jint gridRows,jint block,jint threads,jobject checkpoint){
    // Validate all dimensions before touching writable arrays.
    auto enough=[&](jarray a,int64_t n){return a&&n>=0&&e->GetArrayLength(a)>=n;};
    if(w<2||h<2||rw<1||rh<1||left<0||top<0||int64_t(left)+rw>w||int64_t(top)+rh>h||
       cols<2||gridRows<2||block<1||!checkpoint||
       !enough(ref,int64_t(w)*h)||!enough(src,int64_t(w)*h)||!enough(merged,int64_t(w)*h)||
       !enough(weights,int64_t(rw)*rh)||!enough(ix,rw)||!enough(u,rw)||
       (edge&&!enough(edge,int64_t(rw)*rh))||!enough(dx,int64_t(cols)*gridRows)||!enough(dy,int64_t(cols)*gridRows))return -1;
    jclass cl=e->GetObjectClass(checkpoint);
    jmethodID check=cl?e->GetMethodID(cl,"run","()V"):nullptr;
    if(!check)return -1;
    Array<jintArray,jint> ar(e,ref),as(e,src),am(e,merged,0),ai(e,ix);
    Array<jshortArray,jshort> aw(e,weights,0);
    Array<jfloatArray,jfloat> au(e,u),ae(e,edge),ax(e,dx),ay(e,dy);
    if(!ar.p||!as.p||!am.p||!ai.p||!aw.p||!au.p||(edge&&!ae.p)||!ax.p||!ay.p)return -1;
    for(int i=0;i<rw;i++)if(ai.p[i]<0||ai.p[i]>=cols-1)return -1;
    Kernel k{ar.p,as.p,ai.p,am.p,aw.p,au.p,ae.p,ax.p,ay.p,w,h,left,top,rw,rh,cols,gridRows,block};
    threads=std::clamp(threads,1,6);
    int used=0;
    try{
        for(int from=0;from<rh;from+=32*threads){
            // Non-critical JNI array elements, callback only on the owning Java thread.
            // User pause/cancel is cooperative between groups of row bands.
            e->CallVoidMethod(checkpoint,check);
            if(e->ExceptionCheck())return -1;
            if(threads==1||rh<128){used+=k.rows(from,std::min(rh,from+32*threads));continue;}
            std::array<int,6> counts{};
            std::vector<std::thread> pool;pool.reserve(threads-1);
            try{
                for(int t=1;t<threads;t++){int y=from+t*32;if(y<rh)pool.emplace_back([&,t,y]{counts[t]=k.rows(y,std::min(rh,y+32));});}
                counts[0]=k.rows(from,std::min(rh,from+32));
            }catch(...){for(auto& worker:pool)if(worker.joinable())worker.join();throw;}
            for(auto& worker:pool)worker.join();
            for(int count:counts)used+=count;
        }
    }catch(...){fail(e,"Native AAFE worker failed");return -1;}
    return used;
}


#ifdef AMPY_RUST
extern "C" void ampy_refine(const jint*,const jint*,int,int,double,double,double*);
extern "C" int ampy_local_row(const jint*,const jint*,int,int,int,int,int,int,int,int,int,double,double,float*,float*);
extern "C" JNIEXPORT jdoubleArray JNICALL Java_it_ampy_ampycam_NativeAafe_refineNative(
    JNIEnv* e,jclass,jintArray a,jintArray b,jint w,jint h,jdouble x,jdouble y){
    if(w<8||h<8||!a||!b||int64_t(w)*h>e->GetArrayLength(a)||int64_t(w)*h>e->GetArrayLength(b)||!std::isfinite(x)||!std::isfinite(y))return nullptr;
    Array<jintArray,jint> ar(e,a),br(e,b);if(!ar.p||!br.p)return nullptr;
    double out[2];ampy_refine(ar.p,br.p,w,h,x,y,out);
    auto result=e->NewDoubleArray(2);if(result)e->SetDoubleArrayRegion(result,0,2,out);return result;
}
extern "C" JNIEXPORT jint JNICALL Java_it_ampy_ampycam_NativeAafe_fieldNative(
    JNIEnv* e,jclass,jintArray a,jintArray b,jint w,jint h,jint left,jint top,jint rw,jint rh,
    jint cols,jint rows,jint block,jdouble sx,jdouble sy,jfloatArray dx,jfloatArray dy,jint threads,jobject checkpoint){
    if(!a||!b||!dx||!dy||!checkpoint||w<8||h<8||rw<1||rh<1||left<0||top<0||
       int64_t(left)+rw>w||int64_t(top)+rh>h||block<1||cols!=(rw+block-1)/block+1||rows!=(rh+block-1)/block+1||
       int64_t(w)*h>e->GetArrayLength(a)||int64_t(w)*h>e->GetArrayLength(b)||
       int64_t(cols)*rows>e->GetArrayLength(dx)||int64_t(cols)*rows>e->GetArrayLength(dy)||!std::isfinite(sx)||!std::isfinite(sy))return -1;
    auto cl=e->GetObjectClass(checkpoint);auto check=cl?e->GetMethodID(cl,"run","()V"):nullptr;if(!check)return -1;
    Array<jintArray,jint> ar(e,a),br(e,b);Array<jfloatArray,jfloat> xr(e,dx,0),yr(e,dy,0);
    if(!ar.p||!br.p||!xr.p||!yr.p)return -1;
    threads=std::clamp(threads,1,6);int total=0;
    try{
        for(int from=0;from<rows;from+=threads){
            e->CallVoidMethod(checkpoint,check);if(e->ExceptionCheck())return -1;
            std::array<int,6> counts{};std::vector<std::thread> pool;pool.reserve(threads-1);
            auto work=[&](int t){counts[t]=ampy_local_row(ar.p,br.p,w,h,left,top,rw,rh,cols,from+t,block,sx,sy,xr.p,yr.p);};
            try{for(int t=1;t<threads&&from+t<rows;t++)pool.emplace_back(work,t);work(0);}
            catch(...){for(auto& worker:pool)if(worker.joinable())worker.join();throw;}
            for(auto& worker:pool)worker.join();for(int n:counts)total+=n;
        }
    }catch(...){fail(e,"Native registration failed");return -1;}
    return total;
}
#endif


#ifdef AMPY_RUST
extern "C" void ampy_edge_rows(const jint*,float*,int,int,int,int,int,int,int);
extern "C" void ampy_optical_rows(const jint*,jint*,int,int,int,int,int);
template<class F> static bool rowBands(JNIEnv* e,int rows,int threads,jobject checkpoint,F work){
    auto cl=e->GetObjectClass(checkpoint);auto check=cl?e->GetMethodID(cl,"run","()V"):nullptr;if(!check)return false;
    threads=std::clamp(threads,1,6);
    try{
        for(int from=0;from<rows;from+=64*threads){
            e->CallVoidMethod(checkpoint,check);if(e->ExceptionCheck())return false;
            std::vector<std::thread> pool;pool.reserve(threads-1);
            auto band=[&](int t){int y=from+t*64;work(y,std::min(rows,y+64));};
            try{for(int t=1;t<threads&&from+t*64<rows;t++)pool.emplace_back(band,t);band(0);}
            catch(...){for(auto& worker:pool)if(worker.joinable())worker.join();throw;}
            for(auto& worker:pool)worker.join();
        }
    }catch(...){fail(e,"Native filter worker failed");return false;}
    return true;
}
extern "C" JNIEXPORT jboolean JNICALL Java_it_ampy_ampycam_NativeAafe_edgeNative(JNIEnv* e,jclass,jintArray ref,jfloatArray dst,jint w,jint h,jint left,jint top,jint rw,jint rh,jint threads,jobject checkpoint){
    if(!ref||!dst||!checkpoint||w<2||h<2||rw<1||rh<1||left<0||top<0||int64_t(left)+rw>w||int64_t(top)+rh>h||int64_t(w)*h>e->GetArrayLength(ref)||int64_t(rw)*rh>e->GetArrayLength(dst))return JNI_FALSE;
    Array<jintArray,jint> a(e,ref);Array<jfloatArray,jfloat> d(e,dst,0);
    if(!a.p||!d.p)return JNI_FALSE;
    return rowBands(e,rh,threads,checkpoint,[&](int from,int to){ampy_edge_rows(a.p,d.p,w,h,left,top,rw,from,to);})?JNI_TRUE:JNI_FALSE;
}
extern "C" JNIEXPORT jboolean JNICALL Java_it_ampy_ampycam_NativeAafe_opticalNative(JNIEnv* e,jclass,jintArray src,jintArray dst,jint w,jint h,jint iso,jint threads,jobject checkpoint){
    if(!src||!dst||!checkpoint||e->IsSameObject(src,dst)||w<3||h<3||int64_t(w)*h>e->GetArrayLength(src)||int64_t(w)*h>e->GetArrayLength(dst))return JNI_FALSE;
    Array<jintArray,jint> a(e,src),d(e,dst,0);if(!a.p||!d.p)return JNI_FALSE;
    return rowBands(e,h,threads,checkpoint,[&](int from,int to){ampy_optical_rows(a.p,d.p,w,h,iso,from,to);})?JNI_TRUE:JNI_FALSE;
}
#endif
