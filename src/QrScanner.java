package io.game4.pocket;

import android.Manifest;
import android.app.Activity;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.hardware.Camera;
import android.os.Build;
import android.os.Bundle;
import android.view.Gravity;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.widget.FrameLayout;
import android.widget.TextView;
import com.google.zxing.BinaryBitmap;
import com.google.zxing.DecodeHintType;
import com.google.zxing.MultiFormatReader;
import com.google.zxing.NotFoundException;
import com.google.zxing.PlanarYUVLuminanceSource;
import com.google.zxing.Result;
import com.google.zxing.common.HybridBinarizer;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

public final class QrScanner extends Activity implements SurfaceHolder.Callback,Camera.PreviewCallback {
    static final int CAMERA_PERMISSION=41;
    private final ExecutorService decoder=Executors.newSingleThreadExecutor();
    private final AtomicBoolean decoding=new AtomicBoolean();
    private volatile boolean closed;
    private Camera camera;
    private SurfaceHolder holder;
    private TextView status;
    private int frames;

    @Override protected void onCreate(Bundle state){
        super.onCreate(state);
        getWindow().setStatusBarColor(Color.BLACK);
        getWindow().setNavigationBarColor(Color.BLACK);
        FrameLayout root=new FrameLayout(this);
        SurfaceView preview=new SurfaceView(this);
        holder=preview.getHolder();
        holder.addCallback(this);
        root.addView(preview,new FrameLayout.LayoutParams(-1,-1));
        status=new TextView(this);
        status.setText("扫描联机或游戏同步二维码");
        status.setTextColor(Color.WHITE);
        status.setTextSize(16);
        status.setGravity(Gravity.CENTER);
        status.setBackgroundColor(0xaa101513);
        FrameLayout.LayoutParams label=new FrameLayout.LayoutParams(-1,dp(64),Gravity.BOTTOM);
        root.addView(status,label);
        setContentView(root);
        if(Build.VERSION.SDK_INT>=23&&checkSelfPermission(Manifest.permission.CAMERA)!=PackageManager.PERMISSION_GRANTED)
            requestPermissions(new String[]{Manifest.permission.CAMERA},CAMERA_PERMISSION);
    }

    private int dp(int value){return Math.round(value*getResources().getDisplayMetrics().density);}

    @Override public void surfaceCreated(SurfaceHolder value){holder=value;openCamera();}
    @Override public void surfaceChanged(SurfaceHolder value,int format,int width,int height){
        if(camera!=null)startPreview();
    }
    @Override public void surfaceDestroyed(SurfaceHolder value){closeCamera();}

    @Override public void onRequestPermissionsResult(int request,String[] permissions,int[] results){
        super.onRequestPermissionsResult(request,permissions,results);
        if(request!=CAMERA_PERMISSION)return;
        if(results.length>0&&results[0]==PackageManager.PERMISSION_GRANTED)openCamera();
        else{setResult(RESULT_CANCELED);finish();}
    }

    private void openCamera(){
        if(closed||camera!=null||!holder.getSurface().isValid())return;
        try{
            camera=Camera.open(findBackCamera());
            Camera.Parameters parameters=camera.getParameters();
            Camera.Size size=previewSize(parameters.getSupportedPreviewSizes());
            if(size!=null)parameters.setPreviewSize(size.width,size.height);
            if(parameters.getSupportedFocusModes().contains(Camera.Parameters.FOCUS_MODE_CONTINUOUS_PICTURE))
                parameters.setFocusMode(Camera.Parameters.FOCUS_MODE_CONTINUOUS_PICTURE);
            else if(parameters.getSupportedFocusModes().contains(Camera.Parameters.FOCUS_MODE_AUTO))
                parameters.setFocusMode(Camera.Parameters.FOCUS_MODE_AUTO);
            camera.setParameters(parameters);
            camera.setDisplayOrientation(90);
            camera.setPreviewDisplay(holder);
            camera.setPreviewCallback(this);
            camera.startPreview();
            if(Camera.Parameters.FOCUS_MODE_AUTO.equals(parameters.getFocusMode()))camera.autoFocus((success,current)->{});
        }catch(Exception e){
            closeCamera();
            status.setText("无法打开相机");
        }
    }

    private int findBackCamera(){
        int count=Camera.getNumberOfCameras();
        Camera.CameraInfo info=new Camera.CameraInfo();
        for(int i=0;i<count;i++){
            Camera.getCameraInfo(i,info);
            if(info.facing==Camera.CameraInfo.CAMERA_FACING_BACK)return i;
        }
        return 0;
    }

    private Camera.Size previewSize(java.util.List<Camera.Size> sizes){
        if(sizes==null||sizes.isEmpty())return null;
        Camera.Size best=sizes.get(0);
        for(Camera.Size size:sizes){
            boolean usable=size.width>=640&&size.height>=360;
            boolean bestUsable=best.width>=640&&best.height>=360;
            if(usable&&!bestUsable||usable==bestUsable
                    &&Math.abs(size.width*size.height-640*480)<Math.abs(best.width*best.height-640*480))best=size;
        }
        return best;
    }

    private void startPreview(){
        if(camera==null)return;
        try{
            camera.stopPreview();
            camera.setPreviewDisplay(holder);
            camera.startPreview();
        }catch(Exception e){closeCamera();}
    }

    @Override public void onPreviewFrame(byte[] data,Camera source){
        if(closed||++frames%3!=0||!decoding.compareAndSet(false,true))return;
        Camera.Size size=source.getParameters().getPreviewSize();
        byte[] frame=data.clone();
        decoder.execute(()->{
            try{
                int edge=Math.min(size.width,size.height);
                int left=(size.width-edge)/2,top=(size.height-edge)/2;
                Map<DecodeHintType,Object> hints=new EnumMap<>(DecodeHintType.class);
                hints.put(DecodeHintType.POSSIBLE_FORMATS,EnumSet.of(com.google.zxing.BarcodeFormat.QR_CODE));
                hints.put(DecodeHintType.TRY_HARDER,Boolean.TRUE);
                MultiFormatReader reader=new MultiFormatReader();
                reader.setHints(hints);
                Result found=null;
                PlanarYUVLuminanceSource centered=new PlanarYUVLuminanceSource(
                    frame,size.width,size.height,left,top,edge,edge,false);
                try{found=reader.decodeWithState(new BinaryBitmap(new HybridBinarizer(centered)));}
                catch(NotFoundException ignored){
                    reader.reset();
                    PlanarYUVLuminanceSource full=new PlanarYUVLuminanceSource(
                        frame,size.width,size.height,0,0,size.width,size.height,false);
                    try{found=reader.decodeWithState(new BinaryBitmap(new HybridBinarizer(full)));}
                    catch(NotFoundException alsoIgnored){
                        reader.reset();
                        found=reader.decodeWithState(new BinaryBitmap(new HybridBinarizer(full.rotateCounterClockwise())));
                    }
                }
                final Result decoded=found;
                try{RoomCode.parse(decoded.getText());}
                catch(Exception invalidInvite){
                    runOnUiThread(()->status.setText("识别到二维码，但不是有效的 Game4 邀请码"));
                    return;
                }
                runOnUiThread(()->{
                    if(closed||isFinishing())return;
                    setResult(RESULT_OK,getIntent().putExtra("invite",decoded.getText()));
                    finish();
                });
            }catch(NotFoundException ignored){
            }catch(Exception ignored){
            }finally{
                decoding.set(false);
            }
        });
    }

    private void closeCamera(){
        if(camera==null)return;
        camera.setPreviewCallback(null);
        camera.release();
        camera=null;
    }

    @Override protected void onDestroy(){
        closed=true;
        closeCamera();
        decoder.shutdownNow();
        super.onDestroy();
    }
}
