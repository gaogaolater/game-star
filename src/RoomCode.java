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
    final boolean bluetooth,sync,online;
    final String target,platform,id,file,key,matchId;
    final int code,inputTimeoutMs;

    private RoomCode(JSONObject value) throws JSONException {
        int version=value.getInt("v");
        if(!value.getString("type").equals("game4-room")||(version!=1&&version!=2&&version!=3))throw new JSONException("Invalid invite");
        String method=value.getString("method");
        bluetooth=method.equals("bluetooth");
        online=version==3&&method.equals("colyseus");
        target=value.getString("target");
        platform=value.optString("platform");
        id=value.optString("id");
        file=value.optString("file");
        key=version==2?value.getString("key"):null;
        sync=version==2&&value.getBoolean("sync");
        matchId=version==3?value.getString("match"):null;
        code=version<3?value.getInt("code"):0;
        Object timeout=online?value.opt(OnlineRoom.INPUT_TIMEOUT_EXTRA):null;
        if(timeout!=null&&(!(timeout instanceof Integer)||!OnlineRoom.validInputTimeout((Integer)timeout)))
            throw new JSONException("Invalid input timeout");
        inputTimeoutMs=timeout==null?OnlineRoom.DEFAULT_INPUT_TIMEOUT_MS:(Integer)timeout;
        if(target.isEmpty()||target.length()>248
            ||(version<3&&(code<100000||code>999999))
            ||(!bluetooth&&!online&&(!method.equals("wifi")||LinkRoom.ipv4(target)==null))
            ||(version==3&&(!online||!OnlineRoom.validEndpoint(target)||!OnlineRoom.validRoomId(matchId)
                ||!LinkRoom.supports(platform)||id.isEmpty()||id.length()>64||file.isEmpty()||file.length()>255))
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

    static String onlineInvitation(String endpoint,String match,JSONObject game,int inputTimeoutMs) throws JSONException {
        return new JSONObject().put("type","game4-room").put("v",3).put("method","colyseus")
            .put("target",endpoint).put("match",match).put("platform",game.optString("platform"))
            .put("id",game.optString("id")).put("file",game.optString("file"))
            .put(OnlineRoom.INPUT_TIMEOUT_EXTRA,inputTimeoutMs).toString();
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
