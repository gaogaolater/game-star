package io.game4.pocket;

import android.content.Context;
import android.content.res.AssetFileDescriptor;
import android.graphics.*;
import android.util.LruCache;
import java.io.*;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import org.json.*;

final class Artwork implements Closeable {
    private final LruCache<String,Bitmap> cache=new LruCache<String,Bitmap>(5*1024*1024){
        protected int sizeOf(String k,Bitmap b){return b.getByteCount();}
    };
    private final Context context;
    private final JSONObject index;
    private final AssetFileDescriptor descriptor;
    private final FileInputStream stream;
    Artwork(Context c)throws Exception{
        context=c;index=new JSONObject(Library.read(c.getAssets().open("thumbs.json")));
        descriptor=c.getAssets().openFd("thumbs.pack");
        stream=new FileInputStream(descriptor.getFileDescriptor());
    }
    Bitmap get(JSONObject g){
        String key=g.optString("platform")+"/"+g.optString("file");
        Bitmap b=cache.get(key);if(b!=null)return b;
        String art=g.optString("art");
        if(!art.isEmpty())try(InputStream in=context.getAssets().open("art/"+art+".png")){
            b=BitmapFactory.decodeStream(in);
        }catch(IOException ignored){}
        JSONArray range=index.optJSONArray(key);
        if(b==null && range!=null)try{
            byte[] bytes=new byte[range.getInt(1)];ByteBuffer buf=ByteBuffer.wrap(bytes);
            long start=descriptor.getStartOffset()+range.getLong(0);
            FileChannel channel=stream.getChannel();
            while(buf.hasRemaining())if(channel.read(buf,start+buf.position())<=0)throw new EOFException();
            b=BitmapFactory.decodeByteArray(bytes,0,bytes.length);
        }catch(Exception ignored){}
        if(b==null)b=cartridge(g,key);
        cache.put(key,b);return b;
    }
    static Bitmap cartridge(JSONObject g,String key){
        Bitmap b=Bitmap.createBitmap(152,112,Bitmap.Config.ARGB_8888);Canvas c=new Canvas(b);
        int h=Math.floorMod(key.hashCode(),360);Paint p=new Paint(Paint.ANTI_ALIAS_FLAG);
        c.drawColor(Color.HSVToColor(new float[]{h,.43f,.30f}));
        p.setColor(Color.HSVToColor(new float[]{h,.48f,.79f}));c.drawRoundRect(21,8,131,112,6,6,p);
        p.setColor(0xff1d2528);c.drawRoundRect(28,17,124,82,3,3,p);
        String title=g.optString("title","GAME");String text=title.substring(0,title.offsetByCodePoints(0,Math.min(title.codePointCount(0,title.length()),5)));
        p.setColor(0xfff1efe0);p.setTypeface(Typeface.DEFAULT_BOLD);p.setTextSize(28);p.setTextAlign(Paint.Align.CENTER);
        if(p.measureText(text)>88)p.setTextSize(28*88/p.measureText(text));
        c.drawText(text,76,59,p);p.setTextSize(13);p.setColor(0xff202925);
        c.drawText(g.optString("platform").toUpperCase(java.util.Locale.ROOT),76,101,p);return b;
    }
    public void close()throws IOException{stream.close();descriptor.close();}
}
