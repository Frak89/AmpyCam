package it.ampy.ampycam;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;

/** Small, resolution-independent test badge; never mutates the source raster. */
final class TestWatermark {
    static Bitmap apply(Bitmap source,boolean brain){
        Bitmap copy=source.copy(Bitmap.Config.ARGB_8888,true);
        if(copy==null)throw new IllegalStateException("Watermark copy");
        Canvas c=new Canvas(copy);Paint p=new Paint(Paint.ANTI_ALIAS_FLAG);
        float size=Math.max(24,Math.min(copy.getWidth(),copy.getHeight())*.045f);
        float margin=size*.45f;c.translate(copy.getWidth()-margin-size,copy.getHeight()-margin-size);c.scale(size/24f,size/24f);
        p.setColor(0xB8000000);c.drawRoundRect(-3,-3,27,27,5,5,p);
        p.setColor(0xFFF9FAFB);
        if(!brain){
            Path star=new Path();
            for(int i=0;i<10;i++){double a=-Math.PI/2+i*Math.PI/5;float r=i%2==0?10:4.5f,x=12+r*(float)Math.cos(a),y=12+r*(float)Math.sin(a);if(i==0)star.moveTo(x,y);else star.lineTo(x,y);}
            star.close();c.drawPath(star,p);
        }else{
            p.setStyle(Paint.Style.STROKE);p.setStrokeWidth(1.7f);p.setStrokeCap(Paint.Cap.ROUND);p.setStrokeJoin(Paint.Join.ROUND);
            Path b=new Path();b.moveTo(12,5);b.cubicTo(9,0,4,3,4,7);b.cubicTo(0,8,1,14,4,15);b.cubicTo(2,20,8,23,12,19);b.cubicTo(16,23,22,20,20,15);b.cubicTo(23,14,24,8,20,7);b.cubicTo(20,3,15,0,12,5);b.close();c.drawPath(b,p);
            c.drawLine(12,5,12,19,p);
            Path folds=new Path();folds.moveTo(4,7);folds.quadTo(9,6,9,10);folds.moveTo(4,15);folds.quadTo(9,16,8,12);folds.moveTo(20,7);folds.quadTo(15,6,15,10);folds.moveTo(20,15);folds.quadTo(15,16,16,12);c.drawPath(folds,p);
        }
        return copy;
    }
}
