//! AAFE row kernel. C++ owns JNI references and worker lifetime.
#![allow(clippy::too_many_arguments)]

#[repr(C)]
pub struct Kernel {
    reference: *const i32, src: *const i32, ix: *const i32,
    merged: *mut i32, weights: *mut i16,
    u: *const f32, edge: *const f32, dx: *const f32, dy: *const f32,
    w:i32,h:i32,left:i32,top:i32,rw:i32,rh:i32,cols:i32,grid_rows:i32,block:i32,
}
#[inline] fn channel(c:i32,s:u32)->u32 { (c as u32 >> s)&255 }
#[inline] fn lum(c:i32)->f32 {
    (77*channel(c,16)+150*channel(c,8)+29*channel(c,0)) as f32 /256.0
}
#[inline] fn round_positive(x:f32)->u32 { (x as f64+0.5) as u32 }
#[inline] fn blend_scalar(a:i32,b:i32,t:f32)->i32 {
    let s=1.0-t;
    (0xff000000u32 |
      (round_positive(channel(a,16) as f32*s+channel(b,16) as f32*t)<<16) |
      (round_positive(channel(a,8) as f32*s+channel(b,8) as f32*t)<<8) |
      round_positive(channel(a,0) as f32*s+channel(b,0) as f32*t)) as i32
}
#[cfg(target_arch="aarch64")]
#[inline]
unsafe fn blend(a:i32,b:i32,t:f32)->i32 {
    use std::arch::aarch64::*;
    use std::arch::asm;
    // Unpack B,G,R,A lanes. Separate multiply and add preserve the Java
    // rounding order; an FMA would change some pixels.
    let shifts=vld1q_s32([0,-8,-16,-24].as_ptr());
    let mask=vdupq_n_u32(255);
    let av=vcvtq_f32_u32(vandq_u32(vshlq_u32(vdupq_n_u32(a as u32),shifts),mask));
    let bv=vcvtq_f32_u32(vandq_u32(vshlq_u32(vdupq_n_u32(b as u32),shifts),mask));
    let mut p=vmulq_n_f32(av,1.0-t);
    let q=vmulq_n_f32(bv,t);
    asm!("fadd {p:v}.4s, {p:v}.4s, {q:v}.4s",
         p=inout(vreg) p,q=in(vreg) q,options(pure,nomem,nostack,preserves_flags));
    // Java Math.round: floor(x + 0.5) without a premature f32 rounding.
    let lo=vcvtq_u32_f32(p);
    let frac=vsubq_f32(p,vcvtq_f32_u32(lo));
    let add=vandq_u32(vcgeq_f32(frac,vdupq_n_f32(0.5)),vdupq_n_u32(1));
    let r=vaddq_u32(lo,add);
    (0xff000000 | (vgetq_lane_u32::<2>(r)<<16) |
        (vgetq_lane_u32::<1>(r)<<8) | vgetq_lane_u32::<0>(r)) as i32
}
#[cfg(not(target_arch="aarch64"))]
#[inline] unsafe fn blend(a:i32,b:i32,t:f32)->i32 { blend_scalar(a,b,t) }

#[inline] unsafe fn sample(a:*const i32,w:i32,x:f32,y:f32)->i32 {
    let ix=x as i32;let iy=y as i32;let k=iy*w+ix;
    let fx=x-ix as f32;let fy=y-iy as f32;
    blend(blend(*a.add(k as usize),*a.add((k+1) as usize),fx),
          blend(*a.add((k+w) as usize),*a.add((k+w+1) as usize),fx),fy)
}
#[inline] unsafe fn factor(k:&Kernel,x:i32,y:i32,at:i32)->f32 {
    if x==0||x==k.w-1||y==0||y==k.h-1 {return 1.0}
    let a=k.reference;
    let e=(lum(*a.add((at+1) as usize))-lum(*a.add((at-1) as usize))).abs()+
          (lum(*a.add((at+k.w) as usize))-lum(*a.add((at-k.w) as usize))).abs();
    1.0+e/35.0
}
// SAFETY: the C++ JNI wrapper validates dimensions and ix; buffers remain
// live until all workers join. Each worker writes only its disjoint row band.
// No full mutable slices are created across concurrent worker calls.
#[no_mangle]
pub unsafe extern "C" fn ampy_rust_rows(raw:*const Kernel,from:i32,to:i32)->i32 {
    let k=&*raw;
    let mut used=0;
    for j in from..to {
        let grid=(k.grid_rows-2).min(j/k.block)*k.cols;
        let v=(j%k.block) as f32/k.block as f32;let iv=1.0-v;
        for i in 0..k.rw {
            let at=(j+k.top)*k.w+k.left+i;
            let q=j*k.rw+i;
            let g=(grid+*k.ix.add(i as usize)) as usize;
            let gc=g+k.cols as usize;
            let t=*k.u.add(i as usize);let it=1.0-t;
            let mx=(*k.dx.add(g)*it+*k.dx.add(g+1)*t)*iv+
                   (*k.dx.add(gc)*it+*k.dx.add(gc+1)*t)*v;
            let my=(*k.dy.add(g)*it+*k.dy.add(g+1)*t)*iv+
                   (*k.dy.add(gc)*it+*k.dy.add(gc+1)*t)*v;
            let x=(i+k.left) as f32+mx;let y=(j+k.top) as f32+my;
            if !(x>=0.0 && x<(k.w-1) as f32 && y>=0.0 && y<(k.h-1) as f32) {continue}
            let c=sample(k.src,k.w,x,y);
            let diff=(lum(c)-lum(*k.reference.add(at as usize))).abs();
            if diff>24.0 {continue}
            let weight_ptr=k.weights.add(q as usize);
            let count=*weight_ptr as u16 as u32;
            let mut weight=1.0/(1.0+diff/8.0);
            weight/=if k.edge.is_null(){factor(k,i+k.left,j+k.top,at)}else{*k.edge.add(q as usize)};
            let wt=round_positive(256.0*weight).max(1);
            let dst=k.merged.add(at as usize);
            *dst=blend(*dst,c,wt as f32/(count+wt) as f32);
            *weight_ptr=(count+wt).min(65535) as u16 as i16;
            used+=1;
        }
    }
    used
}
#[cfg(test)]
mod tests {
    use super::*;
    #[test] fn blend_equivalence() {
        let mut seed=2026u32;
        let mut next=||{seed=seed.wrapping_mul(1664525).wrapping_add(1013904223);seed};
        for i in 0..200000 {
            let a=next() as i32;let b=next() as i32;
            let t=match i%5 {0=>0.0,1=>0.5,2=>1.0,_=>(next()>>8) as f32/16777216.0};
            assert_eq!(unsafe{blend(a,b,t)},blend_scalar(a,b,t));
        }
    }
}


// Registration uses the exact original RGB interpolation and gradient costs.
// Unlike accumulation, registration coordinates retain f64 until fractional
// weights are converted to f32, matching Java's fineCost/patchCost.
#[inline] unsafe fn reg_sample(a:*const i32,w:i32,x:f64,y:f64)->f32{
    let ix=x as i32;let iy=y as i32;let k=iy*w+ix;
    let fx=(x-ix as f64) as f32;let fy=(y-iy as f64) as f32;
    lum(blend(blend(*a.add(k as usize),*a.add((k+1) as usize),fx),
        blend(*a.add((k+w) as usize),*a.add((k+w+1) as usize),fx),fy))
}
#[inline] unsafe fn reg_cost(a:*const i32,b:*const i32,w:i32,h:i32,dx:f64,dy:f64,patch:Option<(i32,i32)>)->f64{
    let (x0,x1,y0,y1,step)=if let Some((cx,cy))=patch {
        (2.max(cx-36),(w-2).min(cx+37),2.max(cy-36),(h-2).min(cy+37),6)
    }else{
        let margin=dx.abs().max(dy.abs()).ceil() as i32+3;
        (margin.max(w/5),(w-margin).min(w-w/5),margin.max(h/5),(h-margin).min(h-h/5),2.max(w.min(h)/100))
    };
    let mut err=0.0f64;let mut texture=0.0f64;let mut n=0;
    for y in (y0..y1).step_by(step as usize){for x in (x0..x1).step_by(step as usize){
        let xx=x as f64+dx;let yy=y as f64+dy;
        if xx<2.0||yy<2.0||xx>=(w-2) as f64||yy>=(h-2) as f64{continue}
        let k=(y*w+x) as usize;
        let ax=lum(*a.add(k+1))-lum(*a.add(k-1));
        let ay=lum(*a.add(k+w as usize))-lum(*a.add(k-w as usize));
        let bx=reg_sample(b,w,xx+1.0,yy)-reg_sample(b,w,xx-1.0,yy);
        let by=reg_sample(b,w,xx,yy+1.0)-reg_sample(b,w,xx,yy-1.0);
        err+=if patch.is_some(){40.0f32.min((ax-bx).abs()+(ay-by).abs()) as f64}else{40.0f64.min((ax as f64-bx as f64).abs()+(ay as f64-by as f64).abs())};
        texture+= (ax.abs()+ay.abs()) as f64;n+=1;
    }}
    if n==0||(patch.is_some()&&(n<16||texture/(n as f64)<4.0)){f64::INFINITY}else{err/(n as f64)}
}
#[no_mangle]
pub unsafe extern "C" fn ampy_refine(a:*const i32,b:*const i32,w:i32,h:i32,x:f64,y:f64,out:*mut f64){
    let mut bx=x;let mut by=y;let mut best=reg_cost(a,b,w,h,x,y,None);
    for step in [2.0,1.0,0.5,0.25]{
        let cx=bx;let cy=by;
        for j in -2..=2{for i in -2..=2{
            let xx=cx+i as f64*step;let yy=cy+j as f64*step;
            let c=reg_cost(a,b,w,h,xx,yy,None);
            if c<best-1e-6{best=c;bx=xx;by=yy;}
        }}
    }
    *out=bx;*out.add(1)=by;
}
#[no_mangle]
pub unsafe extern "C" fn ampy_local_row(a:*const i32,b:*const i32,w:i32,h:i32,left:i32,top:i32,rw:i32,rh:i32,cols:i32,row:i32,block:i32,sx:f64,sy:f64,dx:*mut f32,dy:*mut f32)->i32{
    let mut refined=0;
    for i in 0..cols{
        let cx=left+(rw-1).min(i*block);let cy=top+(rh-1).min(row*block);
        let baseline=reg_cost(a,b,w,h,sx,sy,Some((cx,cy)));
        let mut best=baseline;let mut bx=sx;let mut by=sy;
        for yy in [-0.5,0.0,0.5]{for xx in [-0.5,0.0,0.5]{
            let c=reg_cost(a,b,w,h,sx+xx,sy+yy,Some((cx,cy)));
            if c<best{best=c;bx=sx+xx;by=sy+yy;}
        }}
        if baseline.is_finite()&&best<baseline*0.92{refined+=1;}else{bx=sx;by=sy;}
        let k=(row*cols+i) as usize;*dx.add(k)=bx as f32;*dy.add(k)=by as f32;
    }
    refined
}


// Native reference gradient cache: identical integer luma and float weights.
#[no_mangle]
pub unsafe extern "C" fn ampy_edge_rows(a:*const i32,e:*mut f32,w:i32,h:i32,left:i32,top:i32,rw:i32,from:i32,to:i32){
    for j in from..to {
        let y=top+j;
        for i in 0..rw {
            let x=left+i;let at=(y*w+x) as usize;
            let v=if x==0||x==w-1||y==0||y==h-1{1.0}else{
                let d=(lum(*a.add(at+1))-lum(*a.add(at-1))).abs()+
                    (lum(*a.add(at+w as usize))-lum(*a.add(at-w as usize))).abs();
                1.0+d/35.0
            };
            *e.add((j*rw+i) as usize)=v;
        }
    }
}
#[inline] fn optical_y(c:i32)->f32{
    0.299*channel(c,16) as f32+0.587*channel(c,8) as f32+0.114*channel(c,0) as f32
}
#[inline] fn optical_clamp(x:f32)->u32{round_positive(x.max(0.0).min(255.0))}
#[no_mangle]
pub unsafe extern "C" fn ampy_optical_rows(src:*const i32,out:*mut i32,w:i32,h:i32,iso:i32,from:i32,to:i32){
    let strength=if iso>=1600{0.16}else if iso>=800{0.22}else{0.30};
    let chroma=if iso>=800{0.36}else{0.16};
    for j in from..to{
        for i in 0..w{
            let at=(j*w+i) as usize;let center=*src.add(at);
            if i==0||i==w-1||j==0||j==h-1{*out.add(at)=center;continue}
            let q=[*src.add(at-w as usize),*src.add(at+w as usize),*src.add(at-1),*src.add(at+1)];
            let l=optical_y(center);let ys=q.map(optical_y);
            let d=l-(ys[0]+ys[1]+ys[2]+ys[3])*0.25;
            let edge=(ys[0]-ys[1]).abs().max((ys[2]-ys[3]).abs());
            let add=if edge>5.0&&d.abs()>1.4{(d*strength).max(-5.0).min(5.0)}else{0.0};
            let mut r=channel(center,16) as f32;let mut g=channel(center,8) as f32;let mut b=channel(center,0) as f32;
            let (mut rr,mut gg,mut bb,mut sum)=(0.0,0.0,0.0,0.0);
            for k in 0..4{
                let wt=(1.0-(ys[k]-l).abs()/12.0).max(0.0);
                rr+=(channel(q[k],16) as f32-ys[k])*wt;
                gg+=(channel(q[k],8) as f32-ys[k])*wt;
                bb+=(channel(q[k],0) as f32-ys[k])*wt;sum+=wt;
            }
            if sum>0.25{r+=chroma*(rr/sum-(r-l));g+=chroma*(gg/sum-(g-l));b+=chroma*(bb/sum-(b-l));}
            *out.add(at)=(0xff000000|(optical_clamp(r+add)<<16)|(optical_clamp(g+add)<<8)|optical_clamp(b+add)) as i32;
        }
    }
}
#[cfg(test)]
mod native_filter_tests{
    use super::*;
    #[test] fn flat_and_boundary(){
        let a=vec![0xffaabbccu32 as i32;64];let mut edge=vec![0.0;64];let mut dst=vec![0;64];
        unsafe{ampy_edge_rows(a.as_ptr(),edge.as_mut_ptr(),8,8,0,0,8,0,8);ampy_optical_rows(a.as_ptr(),dst.as_mut_ptr(),8,8,800,0,8);}
        assert!(edge.iter().all(|&x|x==1.0));assert_eq!(a,dst);
    }
}
