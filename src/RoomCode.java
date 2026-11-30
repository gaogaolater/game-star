package io.game4.pocket;

import android.graphics.Bitmap;
import android.graphics.Color;
import com.google.zxing.BarcodeFormat;
import com.google.zxing.EncodeHintType;
import com.google.zxing.MultiFormatWriter;
import com.google.zxing.WriterException;
import com.google.zxing.common.BitMatrix;
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel;
import java.util.EnumMap;
import java.util.Map;
import org.json.JSONException;
import org.json.JSONObject;

final class RoomCode {
    final boolean bluetooth,sync;
    final String target,platform,id,file,key;
    final int code;

    private RoomCode(JSONObject value) throws JSONException {
        int version=value.getInt("v");
        if(!value.getString("type").equals("game4-room")||(version!=1&&version!=2))throw new JSONException("Invalid invite");
        String method=value.getString("method");
        bluetooth=method.equals("bluetooth");
        target=value.getString("target");
        platform=value.optString("platform");
        id=value.optString("id");
        file=value.optString("file");
        key=version==2?value.getString("key"):null;
        sync=version==2&&value.getBoolean("sync");
        code=value.getInt("code");
        if(code<100000||code>999999||target.isEmpty()||target.length()>248
            ||(!bluetooth&&(!method.equals("wifi")||LinkRoom.ipv4(target)==null))
            ||(version==2&&!key.matches("[0-9a-f]{32}"))
            ||(version==1&&(!LinkRoom.supports(platform)||id.isEmpty()||id.length()>64||file.isEmpty()||file.length()>255)))
            throw new JSONException("Invalid invite");
    }

    static RoomCode parse(String value) throws JSONException {
        if(value==null||value.length()>1200)throw new JSONException("Invalid invite");
        return new RoomCode(new JSONObject(value));
    }

    static String invitation(LinkRoom room,String target,boolean sync) throws JSONException {
        return new JSONObject().put("type","game4-room").put("v",2).put("method",room.usesBluetooth()?"bluetooth":"wifi")
            .put("target",target).put("code",room.roomCode()).put("key",room.roomKey()).put("sync",sync).toString();
    }

    static Bitmap qr(String value,int size){
        Map<EncodeHintType,Object> hints=new EnumMap<>(EncodeHintType.class);
        hints.put(EncodeHintType.CHARACTER_SET,"UTF-8");
        hints.put(EncodeHintType.ERROR_CORRECTION,ErrorCorrectionLevel.M);
        hints.put(EncodeHintType.MARGIN,4);
        try{
            BitMatrix matrix=new MultiFormatWriter().encode(value,BarcodeFormat.QR_CODE,size,size,hints);
            int[] pixels=new int[size*size];
            for(int y=0;y<size;y++)for(int x=0;x<size;x++)pixels[y*size+x]=matrix.get(x,y)?Color.BLACK:Color.WHITE;
            return Bitmap.createBitmap(pixels,size,size,Bitmap.Config.ARGB_8888);
        }catch(WriterException e){
            throw new IllegalArgumentException("无法生成联机二维码",e);
        }
    }
}
