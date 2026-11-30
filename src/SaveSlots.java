package io.game4.pocket;

import android.app.AlertDialog;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.util.AtomicFile;
import android.util.Log;
import android.view.*;
import android.widget.*;
import java.io.*;
import java.text.DateFormat;
import java.util.*;

final class SaveSlots {
    private final Player player;
    private final File directory,legacy;

    SaveSlots(Player player,File saves,String gameId){
        this.player=player;
        directory=new File(saves,gameId+".slots");
        legacy=new File(saves,gameId+".state");
    }
    private String name(File file){
        if(file.equals(legacy))return "旧版存档";
        return "存档 "+file.getName().split("\\.")[0];
    }
    private File preview(File file){return new File(file.getPath()+".png");}

    void show(boolean save){
        List<File> entries=new ArrayList<>();
        if(legacy.isFile())entries.add(legacy);
        File[] files=directory.listFiles((dir,n)->n.matches("[1-9][0-9]{0,8}\\.state"));
        if(files!=null)for(File f:files)if(f.isFile())entries.add(f);
        entries.sort(Comparator.comparingLong(File::lastModified).reversed().thenComparing(File::getName));
        AlertDialog.Builder builder=new AlertDialog.Builder(player).setTitle(save?"保存进度":"读取进度")
                .setNegativeButton("取消",null);
        if(!save && entries.isEmpty()){
            player.showMenu(builder.setMessage("这个游戏还没有存档").create());
            return;
        }
        BaseAdapter rows=new BaseAdapter(){
            public int getCount(){return entries.size()+(save?1:0);}
            public File getItem(int i){return save&&i==0?null:entries.get(i-(save?1:0));}
            public long getItemId(int i){return i;}
            public View getView(int i,View old,ViewGroup parent){
                File file=getItem(i);
                LinearLayout row=new LinearLayout(player);row.setGravity(Gravity.CENTER_VERTICAL);
                row.setPadding(player.dp(20),player.dp(7),player.dp(16),player.dp(7));
                row.setMinimumHeight(player.dp(52));
                if(file!=null){
                    File png=preview(file);
                    Bitmap thumb=png.isFile()?BitmapFactory.decodeFile(png.getPath()):null;
                    if(thumb!=null){
                        ImageView image=new ImageView(player);image.setImageBitmap(thumb);
                        LinearLayout.LayoutParams size=new LinearLayout.LayoutParams(player.dp(76),player.dp(54));
                        size.rightMargin=player.dp(12);row.addView(image,size);
                    }
                }
                LinearLayout labels=new LinearLayout(player);labels.setOrientation(LinearLayout.VERTICAL);row.addView(labels);
                TextView title=new TextView(player);title.setTextSize(17);
                title.setText(file==null?"＋ 新建存档":name(file));labels.addView(title);
                if(file!=null){
                    TextView time=new TextView(player);time.setTextSize(13);
                    time.setText(DateFormat.getDateTimeInstance(DateFormat.SHORT,DateFormat.MEDIUM).format(new Date(file.lastModified())));
                    labels.addView(time);
                }
                return row;
            }
        };
        player.showMenu(builder.setAdapter(rows,(d,index)->{
            File file=(File)rows.getItem(index);
            if(file==null){
                int number=1;
                while(new File(directory,number+".state").exists())number++;
                perform(true,new File(directory,number+".state"));
            }else if(save){
                AlertDialog confirm=new AlertDialog.Builder(player).setTitle("覆盖"+name(file)+"？")
                        .setMessage("此存档中的进度将被替换。")
                        .setNegativeButton("取消",(a,b)->show(true))
                        .setPositiveButton("覆盖",(a,b)->perform(true,file)).create();
                confirm.setOnCancelListener(a->show(true));player.showMenu(confirm);
            }else perform(false,file);
        }).create());
    }
    private void perform(boolean save,File file){
        player.stateBusy=true;
        int w=player.screen.getWidth(),h=player.screen.getHeight();
        player.worker.post(()->{
            File dir=file.getParentFile();
            boolean ok=(!save || dir.isDirectory() || dir.mkdirs()) && Player.state(save,file.getPath());
            Log.i("Game4",(save?"Save ":"Load ")+file.getName()+" "+ok);
            if(save && ok){
                AtomicFile image=new AtomicFile(preview(file));image.delete();
                if(w>0 && h>0 && player.hasSurface){
                    float scale=160f/Math.max(w,h);
                    Bitmap bitmap=Bitmap.createBitmap(Math.max(1,Math.round(w*scale)),Math.max(1,Math.round(h*scale)),Bitmap.Config.ARGB_8888);
                    try{
                        PixelCopy.request(player.screen,bitmap,result->{
                            try{if(result==PixelCopy.SUCCESS)writePreview(image,bitmap);}
                            finally{bitmap.recycle();finish(true,true);}
                        },player.worker);
                        return;
                    }catch(IllegalArgumentException e){bitmap.recycle();}
                }
            }
            finish(save,ok);
        });
    }
    private void writePreview(AtomicFile image,Bitmap bitmap){
        FileOutputStream out=null;
        try{
            out=image.startWrite();
            if(!bitmap.compress(Bitmap.CompressFormat.PNG,100,out))throw new IOException("PNG compression failed");
            image.finishWrite(out);
        }catch(IOException e){image.failWrite(out);Log.w("Game4","Save preview",e);}
    }
    private void finish(boolean save,boolean ok){
        player.runOnUiThread(()->{
            player.stateBusy=false;
            if(player.closing||player.isFinishing()||player.isDestroyed())return;
            Toast.makeText(player,ok?(save?"进度已保存":"已读取进度"):(save?"保存失败":"读取存档失败"),Toast.LENGTH_SHORT).show();
            if(!ok){show(save);return;}
            player.menu=false;player.worker.post(player::schedule);
        });
    }
}
