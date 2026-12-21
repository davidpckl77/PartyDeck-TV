package app.partydeck;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Typeface;
import android.text.TextUtils;
import android.text.TextPaint;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewOutlineProvider;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.TextView;
import java.util.Locale;

import static app.partydeck.Visuals.*;

/** The layout is measured on a 1280x720 TV canvas, with space at the edges for overscan. */
class Board extends FrameLayout {
    private final float scale;

    Board(Context context, float scale) {
        super(context);
        this.scale = scale;
    }

    int px(float n) { return Math.round(n*scale); }

    <T extends View> T add(T v, int x, int y, int w, int h) {
        LayoutParams params = new LayoutParams(px(w), px(h));
        params.leftMargin = px(x);
        params.topMargin = px(y);
        addView(v,params);
        return v;
    }

    View panel(int x,int y,int w,int h,int radius,int color,int border) {
        View v = add(new View(getContext()),x,y,w,h);
        v.setBackground(box(color,px(radius),border,border==0?0:Math.max(1,px(1))));
        return v;
    }

    TextView text(String content,int x,int y,int w,int h,int size,int color,boolean bold) {
        TextView t = new TextView(getContext());
        t.setTextSize(TypedValue.COMPLEX_UNIT_PX,px(size));
        t.setTypeface(Typeface.create(bold?"sans-serif-medium":"sans-serif",Typeface.NORMAL));
        t.setGravity(Gravity.CENTER_VERTICAL|Gravity.START);
        t.setTextColor(color);
        t.setIncludeFontPadding(false);
        t.setSingleLine(true);
        t.setEllipsize(TextUtils.TruncateAt.END);
        t.setText(content);
        return add(t,x,y,w,h);
    }

    TextView center(String content,int x,int y,int w,int h,int size,int color,boolean bold) {
        TextView t=text(content,x,y,w,h,size,color,bold);
        t.setGravity(Gravity.CENTER);
        return t;
    }

    TextView copy(String content,int x,int y,int w,int h,int size,int color) {
        TextView t=text(content,x,y,w,h,size,color,false);
        t.setSingleLine(false);
        t.setLineSpacing(px(4),1f);
        t.setGravity(Gravity.TOP|Gravity.START);
        return t;
    }

    TextView title(String content,int x,int y,int w,int h,int size) {
        TextView t=text(content,x,y,w,h,size,WHITE,true);
        t.setTypeface(Typeface.create("sans-serif",Typeface.BOLD));
        t.setLetterSpacing(-.035f);
        return t;
    }

    // Reapplying the same text can still rebuild a layout and dirty a large
    // part of the board. The displayed value is the source of truth.
    static boolean setTextIfChanged(TextView view,String value) {
        if (TextUtils.equals(view.getText(),value)) return false;
        view.setText(value);
        return true;
    }

    static void describeIfChanged(View view,String label) {
        if (!TextUtils.equals(view.getContentDescription(),label)) view.setContentDescription(label);
    }

    private static final class Fit {
        final int width, preferred, min;
        Fit(int width,int preferred,int min) {
            this.width=width;
            this.preferred=preferred;
            this.min=min;
        }
    }

    void fit(TextView t,String value,int preferred,int min) {
        int width = t.getLayoutParams().width;
        Fit last=t.getTag() instanceof Fit ? (Fit)t.getTag() : null;
        if (last!=null && last.width==width && last.preferred==preferred && last.min==min
                && TextUtils.equals(t.getText(),value)) return;
        // Measure off-view. Only the final size should reach the layout.
        TextPaint measure=new TextPaint(t.getPaint());
        int size=preferred;
        measure.setTextSize(px(size));
        while (size>min && measure.measureText(value)>width) measure.setTextSize(px(--size));
        if (t.getTextSize()!=px(size)) t.setTextSize(TypedValue.COMPLEX_UNIT_PX,px(size));
        setTextIfChanged(t,value);
        t.setTag(new Fit(width,preferred,min));
    }

    Glyph glyph(String icon,int x,int y,int size,int color) {
        return add(new Glyph(getContext(),icon,color),x,y,size,size);
    }

    ImageView picture(int x,int y,int size,int radius,boolean qr) {
        ImageView v = add(new ImageView(getContext()),x,y,size,size);
        v.setBackground(box(qr?0xffffffff:PANEL,px(radius),0,0));
        v.setOutlineProvider(ViewOutlineProvider.BACKGROUND);
        v.setClipToOutline(true);
        v.setScaleType(qr?ImageView.ScaleType.CENTER:ImageView.ScaleType.CENTER_CROP);
        return v;
    }

    void brand(String subtitle) {
        glyph("mark",62,42,35,MINT);
        title("PartyDeck",108,36,155,46,31);
        if(!subtitle.isEmpty()) {
            panel(277,45,1,28,0,0x48ffffff,0);
            text(subtitle,300,38,365,40,20,MUTED,false);
        }
    }

    private void action(View v,String description,Runnable click) {
        // Each control already draws its own high-contrast focus ring. Android's
        // additional rectangular highlight animates even as we hide the page.
        if(android.os.Build.VERSION.SDK_INT>=26) v.setDefaultFocusHighlightEnabled(false);
        v.setId(View.generateViewId());
        v.setContentDescription(description);
        v.setFocusable(true);
        v.setFocusableInTouchMode(false);
        v.setClickable(true);
        v.setOnClickListener(view -> click.run());
    }

    TextView button(String label,int x,int y,int w,int h,Runnable click) {
        TextView t=center(label,x,y,w,h,19,WHITE,true);
        action(t,label,click);
        t.setPadding(px(12),0,px(12),0);
        t.setOnFocusChangeListener((v,focus)->{
            t.setTextColor(focus?INK:WHITE);
            v.setBackground(box(focus?MINT:0x1dffffff,px(h/2),0,0));
        });
        t.getOnFocusChangeListener().onFocusChange(t,false);
        return t;
    }

    Glyph round(String icon,String label,int x,int y,int size,boolean primary,Runnable click) {
        Glyph g=glyph(icon,x,y,size,WHITE);
        action(g,label,click);
        g.setOnFocusChangeListener((v,focus)->{
            g.tint=focus||primary ? INK : WHITE;
            g.setBackground(box(focus?MINT:primary?WHITE:0x1dffffff,px(size/2),0,0));
            g.invalidate();
            g.setScaleX(focus?1.08f:1);
            g.setScaleY(focus?1.08f:1);
        });
        g.getOnFocusChangeListener().onFocusChange(g,false);
        return g;
    }

    View target(String description,int x,int y,int w,int h,int radius,Runnable click) {
        View v=add(new View(getContext()),x,y,w,h);
        action(v,description,click);
        v.setOnFocusChangeListener((view,focus)->
                view.setBackground(box(focus?0x1265f5c5:0,px(radius),MINT,focus?px(3):0)));
        return v;
    }

    EditText input(String label,int x,int y,int w,int type,int imeAction) {
        text(label,x,y,w,25,17,MUTED,true);
        EditText e=add(new EditText(getContext()),x,y+31,w,55);
        e.setSingleLine(true);
        e.setInputType(type);
        e.setImeOptions(imeAction|EditorInfo.IME_FLAG_NO_EXTRACT_UI);
        e.setPadding(px(17),0,px(17),0);
        e.setTextColor(WHITE);
        e.setTextSize(TypedValue.COMPLEX_UNIT_PX,px(20));
        e.setContentDescription(label);
        e.setId(View.generateViewId());
        e.setSaveEnabled(false);
        e.setOnFocusChangeListener((v,f)->v.setBackground(box(0xaa080e18,px(12),f?MINT:0x44ffffff,px(f?3:1))));
        e.getOnFocusChangeListener().onFocusChange(e,false);
        return e;
    }

    static void row(View... views) {
        for(int i=0;i<views.length-1;i++){
            views[i].setNextFocusRightId(views[i+1].getId());
            views[i+1].setNextFocusLeftId(views[i].getId());
        }
    }

    static void column(View... views) {
        for(int i=0;i<views.length-1;i++){
            views[i].setNextFocusDownId(views[i+1].getId());
            views[i+1].setNextFocusUpId(views[i].getId());
        }
    }

    static String duration(int seconds) {
        if (seconds<0) return "–:––";
        if (seconds>=3600) return String.format(Locale.US,"%d:%02d:%02d",seconds/3600,(seconds/60)%60,seconds%60);
        return String.format(Locale.US,"%d:%02d",seconds/60,seconds%60);
    }
}
