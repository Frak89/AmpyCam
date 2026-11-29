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
