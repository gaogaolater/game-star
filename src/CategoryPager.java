package io.game4.pocket;

import android.animation.ValueAnimator;
import android.content.Context;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.animation.DecelerateInterpolator;
import android.widget.FrameLayout;
import java.util.function.IntConsumer;
import java.util.function.IntFunction;

/** Only the current list and its immediate neighbors need to be laid out. */
final class CategoryPager extends FrameLayout {
    private final View[] pages;
    private final IntFunction<View> createPage;
    private final IntConsumer onSelected;
    private final int slop, flingSpeed;
    private int selected;
    private float downX,downY,startPosition,position;
    private boolean dragging,vertical,ignoreTouch;
    private VelocityTracker velocity;
    private ValueAnimator animation;

    CategoryPager(Context context,int count,IntFunction<View> create,IntConsumer select){
        super(context);
        pages=new View[count];createPage=create;onSelected=select;
        slop=ViewConfiguration.get(context).getScaledTouchSlop();
        flingSpeed=Math.round(450*getResources().getDisplayMetrics().density);
    }
    View current(){return pages[selected];}
    void clearPages(){
        stopAnimation();
        ignoreTouch=true;
        removeAllViews();
        java.util.Arrays.fill(pages,null);
    }
    void select(int index,boolean animate){
        if(index<0||index>=pages.length)return;
        stopAnimation();
        selected=index;
        for(int i=Math.max(0,index-1);i<=Math.min(index+1,pages.length-1);i++){
            if(pages[i]==null){
                pages[i]=createPage.apply(i);
                pages[i].setTranslationX((i-position)*getWidth());
                addView(pages[i],-1,-1);
            }
            pages[i].setImportantForAccessibility(i==index?IMPORTANT_FOR_ACCESSIBILITY_AUTO:IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        }
        onSelected.accept(index);
        float distance=Math.abs(index-position);
        if(!animate||distance<.001f||distance>1.01f||getWidth()==0){
            move(index);trimPages();return;
        }
        animation=ValueAnimator.ofFloat(position,index);
        animation.setDuration(Math.round(140+150*distance));
        animation.setInterpolator(new DecelerateInterpolator(1.5f));
        animation.addUpdateListener(a->{
            move((float)a.getAnimatedValue());
            if(a.getAnimatedFraction()>=1f)trimPages();
        });
        animation.start();
    }
    private void trimPages(){
        for(int i=0;i<pages.length;i++){
            if(pages[i]!=null&&Math.abs(i-selected)>1){removeView(pages[i]);pages[i]=null;}
        }
    }
    private void move(float value){
        position=Math.max(0,Math.min(pages.length-1,value));
        for(int i=0;i<pages.length;i++){
            if(pages[i]!=null)pages[i].setTranslationX((i-position)*getWidth());
        }
    }
    private void stopAnimation(){
        if(animation!=null){animation.cancel();animation=null;}
    }
    protected void onSizeChanged(int w,int h,int oldW,int oldH){
        super.onSizeChanged(w,h,oldW,oldH);move(position);
    }
    @Override public boolean dispatchTouchEvent(MotionEvent e){
        int action=e.getActionMasked();
        if(action==MotionEvent.ACTION_DOWN){
            dragging=animation!=null&&animation.isRunning();
            stopAnimation();vertical=false;ignoreTouch=false;
            downX=e.getX();downY=e.getY();startPosition=position;
            recycleVelocity();velocity=VelocityTracker.obtain();
        }
        if(velocity!=null)velocity.addMovement(e);
        if(action==MotionEvent.ACTION_POINTER_DOWN){
            ignoreTouch=true;
            if(dragging)select(selected,true);
        }
        float dx=e.getX()-downX,dy=e.getY()-downY;
        if(action==MotionEvent.ACTION_MOVE&&!ignoreTouch&&!vertical){
            if(!dragging&&Math.abs(dx)>slop&&Math.abs(dx)>Math.abs(dy)*1.3f){
                MotionEvent cancel=MotionEvent.obtain(e);
                cancel.setAction(MotionEvent.ACTION_CANCEL);super.dispatchTouchEvent(cancel);cancel.recycle();
                dragging=true;
            }
            if(dragging)move(startPosition-dx/Math.max(1,getWidth()));
            else if(Math.abs(dy)>slop)vertical=true;
        }
        boolean consumed=dragging;
        if(action==MotionEvent.ACTION_UP||action==MotionEvent.ACTION_CANCEL){
            if(dragging&&!ignoreTouch){
                int target=selected;
                if(action==MotionEvent.ACTION_UP&&velocity!=null){
                    velocity.computeCurrentVelocity(1000);
                    float speed=velocity.getXVelocity();
                    target=Math.round(position);
                    if(Math.abs(speed)>flingSpeed&&Math.abs(dx)>2*slop)
                        target=speed<0?(int)Math.floor(position)+1:(int)Math.ceil(position)-1;
                }
                select(Math.max(0,Math.min(target,pages.length-1)),true);
            }
            recycleVelocity();dragging=false;
        }
        return consumed||super.dispatchTouchEvent(e);
    }
    private void recycleVelocity(){if(velocity!=null){velocity.recycle();velocity=null;}}
    @Override protected void onDetachedFromWindow(){
        stopAnimation();recycleVelocity();super.onDetachedFromWindow();
    }
}
