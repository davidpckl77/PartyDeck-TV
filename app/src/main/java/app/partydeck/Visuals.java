package app.partydeck;

import android.content.Context;
import android.graphics.*;
import android.graphics.drawable.GradientDrawable;
import android.view.View;
import android.view.accessibility.AccessibilityNodeInfo;

import com.google.zxing.BarcodeFormat;
import com.google.zxing.EncodeHintType;
import com.google.zxing.common.BitMatrix;
import com.google.zxing.qrcode.QRCodeWriter;
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel;

import java.util.EnumMap;
import java.util.Map;
import java.util.Random;

final class Visuals {
    static final int MINT = 0xff65f5c5, INK = 0xff0c111a, WHITE = 0xfff9fbff, MUTED = 0xffa9b3c4;
    static final int PANEL = 0xff191f2c, PEACH = 0xffffb878;

    static GradientDrawable box(int color, int radius, int border, int stroke) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(radius);
        if (stroke > 0) d.setStroke(stroke, border);
        return d;
    }

    static final class Backdrop extends View {
        // The two soft washes have no sharp edges. Composite them once in
        // 225 KiB instead of shading every TV pixel twice on each page change.
        private final Bitmap image=Bitmap.createBitmap(320,180,Bitmap.Config.ARGB_8888);
        private final Paint filter=new Paint(Paint.FILTER_BITMAP_FLAG);
        private final Rect bounds=new Rect();

        Backdrop(Context context) {
            super(context);
            Canvas c=new Canvas(image);
            Paint p=new Paint();
            float w=image.getWidth(), h=image.getHeight();
            c.drawColor(0xff0c1019);
            p.setShader(new RadialGradient(w*.13f, 0, w*.56f, 0xff15323a, 0x0015323a, Shader.TileMode.CLAMP));
            c.drawPaint(p);
            p.setShader(new RadialGradient(w*.92f,h*.58f,w*.53f,0xff312342,0x00312342,Shader.TileMode.CLAMP));
            c.drawPaint(p);
            image.setHasAlpha(false);
        }

        @Override protected void onDraw(Canvas c) {
            bounds.set(0,0,getWidth(),getHeight());
            c.drawBitmap(image,null,bounds,filter);
        }
    }

    static class Glyph extends View {
        String icon;
        int tint;
        final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        Glyph(Context c, String icon, int color) {
            super(c); this.icon = icon; tint = color;
        }
        void set(String icon, int color) {
            if (this.icon.equals(icon) && tint==color) return;
            this.icon=icon;
            tint=color;
            invalidate();
        }
        @Override protected void onDraw(Canvas c) {
            c.scale(getWidth()/32f, getHeight()/32f);
            if (isClickable()) c.scale(.56f,.56f,16,16);
            p.setColor(tint);
            p.setStrokeCap(Paint.Cap.ROUND);
            p.setStyle(Paint.Style.FILL);
            p.setStrokeWidth(2.4f);
            Path path = new Path();
            switch (icon) {
                case "mark":
                    int[] bars = {10,21,31,18,12};
                    for (int i=0;i<5;i++) {
                        float x=1+6.4f*i;
                        c.drawRoundRect(x,16-bars[i]/2f,x+4.7f,16+bars[i]/2f,3,3,p);
                    }
                    break;
                case "pause":
                    c.drawRoundRect(7,5,13.5f,27,1.8f,1.8f,p);
                    c.drawRoundRect(18.5f,5,25,27,1.8f,1.8f,p);
                    break;
                case "prev": case "next": case "play":
                    if (icon.equals("prev")) c.scale(-1,1,16,16);
                    if (icon.equals("play")) c.translate(3,0);
                    else c.drawRoundRect(23,6,27,26,1,1,p);
                    path.moveTo(5,5); path.lineTo(22,16); path.lineTo(5,27); path.close();
                    p.setPathEffect(new CornerPathEffect(2)); c.drawPath(path,p); p.setPathEffect(null);
                    break;
                case "speaker":
                    p.setStyle(Paint.Style.STROKE);
                    c.drawRoundRect(6,2,26,30,4,4,p);
                    c.drawCircle(16,19.5f,6,p); c.drawPoint(16,8,p);
                    break;
                case "gear":
                    p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(3);
                    c.drawCircle(16,16,10,p); c.drawCircle(16,16,3.6f,p);
                    p.setStrokeWidth(4);
                    for(int i=0;i<8;i++) {c.drawLine(16,3,16,5,p);c.rotate(45,16,16);}
                    break;
                case "plus":
                    c.drawLine(6,16,26,16,p); c.drawLine(16,6,16,26,p); break;
                case "list":
                    for(int i=8;i<=24;i+=8) {c.drawPoint(4,i,p);c.drawLine(10,i,28,i,p);}
                    break;
                case "zoom":
                    p.setStyle(Paint.Style.STROKE);
                    for (int i=0;i<4;i++) {
                        c.drawLine(4,4,12,4,p);c.drawLine(4,4,4,12,p);c.rotate(90,16,16);
                    }
                    break;
                case "back": case "forward":
                    if(icon.equals("forward")) c.scale(-1,1,16,16);
                    c.drawLine(5,16,27,16,p); c.drawLine(5,16,14,7,p); c.drawLine(5,16,14,25,p);
                    break;
            }
        }
    }

    /** One small display list for both moving parts of the clock. */
    static final class Progress extends View {
        private final PlaybackTime time = new PlaybackTime();
        private final Paint text = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint track = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final int left, height, baseline;

        Progress(Board board) {
            super(board.getContext());
            setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_YES);
            track.setColor(0x38ffffff);
            fill.setColor(MINT);
            text.setColor(MUTED);
            text.setTypeface(Typeface.create("sans-serif",Typeface.NORMAL));
            text.setTextSize(board.px(16));
            Paint.FontMetricsInt font = text.getFontMetricsInt();
            // Match the fixed duration label's centered, unpadded baseline.
            baseline = board.px(279) - board.px(270)
                    + (board.px(26) - (font.descent - font.ascent)) / 2 - font.ascent;
            left = board.px(365) - board.px(364);
            height = board.px(5);
        }

        void set(int seconds, int duration) {
            if (time.update(seconds,duration)) invalidate();
        }

        @Override public void onInitializeAccessibilityNodeInfo(AccessibilityNodeInfo info) {
            super.onInitializeAccessibilityNodeInfo(info);
            // Report the current time on demand without announcing every tick.
            info.setContentDescription("Elapsed " + time);
        }

        @Override protected void onDraw(Canvas c) {
            c.drawRoundRect(left,0,getWidth(),height,height,height,track);
            if (time.fraction>0)
                c.drawRoundRect(left,0,left+(getWidth()-left)*time.fraction,height,height,height,fill);
            c.drawText(time.digits,time.start,time.digits.length-time.start,0,baseline,text);
        }
    }

    /** Render whole modules with a white quiet zone even at 720p. */
    static Bitmap qr(String link, int pixels) throws Exception {
        Map<EncodeHintType, Object> hints = new EnumMap<>(EncodeHintType.class);
        hints.put(EncodeHintType.MARGIN, 4);
        hints.put(EncodeHintType.ERROR_CORRECTION, ErrorCorrectionLevel.M);
        hints.put(EncodeHintType.CHARACTER_SET, "UTF-8");
        BitMatrix modules = new QRCodeWriter().encode(link, BarcodeFormat.QR_CODE, pixels, pixels, hints);
        Bitmap b = Bitmap.createBitmap(modules.getWidth(), modules.getHeight(), Bitmap.Config.ARGB_8888);
        int[] row = new int[b.getWidth()];
        for (int y=0; y<b.getHeight(); y++) {
            for (int x=0; x<row.length; x++) row[x] = modules.get(x,y) ? 0xff090e1a : Color.WHITE;
            b.setPixels(row,0,row.length,0,y,row.length,1);
        }
        return b;
    }

    // Original screen-printed record sleeve for songs without artwork.
    static Bitmap sleeve(int seed, boolean large) {
        int size = large ? 640 : 120;
        Bitmap b = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(b);
        c.scale(size/512f, size/512f);
        int[][] palettes = {
            {0xff382276,0xfffa5c6e,0xffffca70},
            {0xff174286,0xff0fa5bd,0xff9bf7cf},
            {0xff151640,0xff9965fc,0xfffabbe8},
            {0xff561648,0xffef5238,0xffffe196}
        };
        int[] colors = palettes[large ? 0 : (seed & 3)];
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setShader(new LinearGradient(0,0,230,530,colors,null,Shader.TileMode.CLAMP));
        c.drawPaint(p);
        p.setShader(null);
        c.save();
        c.rotate(-25,256,256);
        for (int i=0;i<21;i++) {
            p.setColor(i%2==0? 0x22fffadd:0x0808102e);
            c.drawRect(-140,i*42-180,660,i*42-158,p);
        }
        c.restore();
        c.translate(256,259);
        p.setColor(0x55220930); c.drawCircle(0,10,187,p);
        p.setShader(new SweepGradient(0,0,new int[]{0xff130f22,0xff392043,0xff9e506c,
            0xff40254c,0xff120f21,0xff1c1533,0xff1e152e,0xff32204b,0xff715d9e,0xff292041,
            0xff0c0f23,0xff110c26,0xff130f22},null));
        c.drawCircle(0,0,188,p);
        p.setShader(null);
        p.setStyle(Paint.Style.STROKE);
        for (int i=73;i<187;i+=2) {
            p.setColor(i%9==0 ? 0x558ca4ed:0x24ffe5ff); p.setStrokeWidth(i%9==0 ? 1.2f:.7f);
            c.drawCircle(0,0,i,p);
        }
        p.setStyle(Paint.Style.FILL);
        p.setColor(colors[2]); c.drawCircle(0,0,65,p);
        p.setColor(colors[1]); c.drawArc(-65,-65,65,65,-20,180,false,p);
        p.setColor(0xff1e132e); c.drawCircle(0,0,9,p);
        p.setColor(0xfffff7d8);
        for(int[] pos : new int[][]{{-160,-141,34},{151,142,24},{181,107,10}}) {
            int x=pos[0],y=pos[1],r=pos[2];
            Path star=new Path();
            star.moveTo(x,y-r); star.quadTo(x+2,y-2,x+r,y); star.quadTo(x+2,y+2,x,y+r);
            star.quadTo(x-2,y+2,x-r,y); star.quadTo(x-2,y-2,x,y-r);
            c.drawPath(star,p);
        }
        if (large) {
            Random rnd = new Random(17);
            for (int i=0;i<45000;i++) {
                p.setColor(rnd.nextBoolean()?0x23ffe2cc:0x20050919);
                c.drawPoint(rnd.nextFloat()*512-256,rnd.nextFloat()*512-259,p);
            }
        }
        return b;
    }
}
