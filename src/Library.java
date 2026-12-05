package io.game4.pocket;

import android.content.Context;
import android.net.Uri;
import android.util.Log;
import java.io.*;
import java.nio.channels.FileLock;
import java.nio.file.Files;
import java.util.*;
import java.util.zip.*;
import org.json.*;

final class Library {
    static final String[] KEYS={"nes","snes","md","gba","gb","gbc","arcade","psx","dos","android"};
    static final String[] NAMES={"FC","SFC","Mega Drive","GBA","Game Boy","GBC","街机","PlayStation","DOS","Android"};
    static final String[] CORES={"fceumm","snes9x","genesis_plus_gx","mgba","gambatte","gambatte","fbneo","pcsx_rearmed","dosbox_pure"};
    static int position(String key){return Arrays.asList(KEYS).indexOf(key);}
    static String label(String key){return NAMES[position(key)];}
    static boolean canSync(String key){int index=position(key);return index>=0&&index<CORES.length;}
    static ArrayList<JSONObject> localGames(Context c) throws IOException,JSONException {
        ArrayList<JSONObject> games=new ArrayList<>();
        JSONArray builtIn=new JSONArray(read(c.getAssets().open("games.json")));
        JSONArray imports=new JSONArray(c.getSharedPreferences("library",0).getString("imports","[]"));
        for(JSONArray rows:new JSONArray[]{builtIn,imports})
            for(int i=0;i<rows.length();i++)games.add(rows.getJSONObject(i));
        games.addAll(GameTransfer.receivedGames(c));
        return games;
    }
    static File mediaLibrary(Context c) {
        File[] roots=c.getExternalMediaDirs();
        return roots.length==0 || roots[0]==null ? null : new File(roots[0],"game4");
    }
    static ArrayList<JSONObject> syncedGames(Context c) throws IOException,JSONException {
        ArrayList<JSONObject> games=new ArrayList<>();
        File root=mediaLibrary(c);
        if(root==null)return games;
        File index=new File(root,"catalog.json");
        if(!index.isFile())return games;
        JSONArray rows=new JSONArray(read(new FileInputStream(index)));
        for(int i=0;i<rows.length();i++){
            JSONObject g=rows.getJSONObject(i);
            String folder=g.getString("folder"),name=g.getString("file");
            if(position(g.getString("platform"))<0 || !folder.matches("00[0-7]|Roms")
                || !g.getString("id").matches("[0-9]+") || name.isEmpty()
                || !new File(name).getName().equals(name) || name.equals("..") || name.equals("."))continue;
            games.add(g);
        }
        return games;
    }
    static String read(InputStream input) throws IOException {
        ByteArrayOutputStream out=new ByteArrayOutputStream();
        try(InputStream in=input){copy(in,out);}
        return out.toString("UTF-8");
    }
    static void copy(InputStream in,OutputStream out) throws IOException {
        byte[] buf=new byte[64*1024]; int n;
        while((n=in.read(buf))!=-1) out.write(buf,0,n);
    }
    static void atomicCopy(InputStream input,File target) throws IOException {
        if(input==null)throw new IOException("无法读取文件");
        File tmp=null;
        try(InputStream in=input){
            target.getParentFile().mkdirs();
            tmp=File.createTempFile("copy-", ".part",target.getParentFile());
            try(OutputStream out=new FileOutputStream(tmp)){copy(in,out);}
            if(!tmp.renameTo(target))throw new IOException("文件保存失败");
        }finally{
            if(tmp!=null)tmp.delete();
        }
    }
    private static File coreSystemDirectory(Context c,String core) throws IOException {
        File directory=new File(c.getFilesDir(),"system/"+core);
        if(!directory.mkdirs()&&!directory.isDirectory())throw new IOException("无法创建核心系统目录");
        return directory;
    }
    // Main and Player run in separate processes, so both writers take the same file lock.
    static synchronized File prepareCoreSystem(Context c,String core) throws IOException {
        File directory=coreSystemDirectory(c,core);
        String assetDirectory="system/"+core;
        String[] assets=c.getAssets().list(assetDirectory);
        if(assets==null||assets.length==0)return directory;
        try(RandomAccessFile lockFile=new RandomAccessFile(new File(directory,".install.lock"),"rw");
                FileLock ignored=lockFile.getChannel().lock()){
            for(String name:assets){
                File target=new File(directory,name);
                if(!target.isFile())atomicCopy(c.getAssets().open(assetDirectory+"/"+name),target);
            }
        }catch(IOException e){
            throw new IOException("无法准备 "+core+" 的系统文件，请检查设备存储空间后重试。",e);
        }
        return directory;
    }
    static synchronized void importCoreSystemFile(Context c,String core,String name,Uri uri) throws IOException {
        File directory=coreSystemDirectory(c,core);
        try(RandomAccessFile lockFile=new RandomAccessFile(new File(directory,".install.lock"),"rw");
                FileLock ignored=lockFile.getChannel().lock()){
            atomicCopy(c.getContentResolver().openInputStream(uri),new File(directory,name));
        }
    }
    static boolean arcadeArchive(String name) {
        String lowercase=name.toLowerCase(Locale.ROOT);
        return lowercase.endsWith(".zip")||lowercase.endsWith(".7z");
    }
    static File linkArcadeArchives(Context c,File current,File directory) throws IOException,JSONException {
        // Keep each archive available under FBNeo's lowercase set name while leaving the library file in place.
        Set<String> linked=new HashSet<>();
        File rom=linkArcadeArchive(current,directory,linked);
        File[] neighbors=current.getParentFile().listFiles((dir,name)->arcadeArchive(name));
        if(neighbors!=null){
            Arrays.sort(neighbors);
            for(File archive:neighbors)if(archive.isFile())linkArcadeArchive(archive,directory,linked);
        }
        linkArcadeCatalog(c,localGames(c),directory,linked);
        ArrayList<JSONObject> synced;
        try{synced=syncedGames(c);}
        catch(IOException|JSONException e){
            Log.w("Game4","Cannot read synced arcade catalog",e);
            return rom;
        }
        linkArcadeCatalog(c,synced,directory,linked);
        return rom;
    }
    private static void linkArcadeCatalog(Context c,List<JSONObject> games,File directory,Set<String> linked) throws IOException,JSONException {
        for(JSONObject game:games){
            String name=game.optString("file");
            if(!game.optString("platform").equals("arcade")||!arcadeArchive(name)||linked.contains(name.toLowerCase(Locale.ROOT)))continue;
            File archive=rawFile(c,game);
            if(archive.isFile())linkArcadeArchive(archive,directory,linked);
        }
    }
    private static File linkArcadeArchive(File archive,File directory,Set<String> linked) throws IOException {
        String name=archive.getName().toLowerCase(Locale.ROOT);
        File link=new File(directory,name);
        if(linked.add(name))Files.createSymbolicLink(link.toPath(),archive.toPath());
        return link;
    }
    private static File gameDirectory(Context c,JSONObject g) throws JSONException {
        return new File(c.getFilesDir(),"games/"+g.getString("id"));
    }
    static File rawFile(Context c,JSONObject g) throws IOException,JSONException {
        String name=g.getString("file");
        if(g.has("folder")){
            File root=mediaLibrary(c);
            if(root==null)throw new IOException("游戏目录不可用");
            return new File(new File(root,g.getString("folder")),name);
        }
        return new File(gameDirectory(c,g),name);
    }
    static File prepare(Context c,JSONObject g) throws IOException,JSONException {
        String platform=g.getString("platform"), name=g.getString("file");
        File dir=gameDirectory(c,g),raw=rawFile(c,g);
        if(!raw.isFile()){
            if(!g.has("asset")||g.has("folder"))throw new IOException("找不到游戏文件："+name);
            atomicCopy(c.getAssets().open(g.getString("asset")),raw);
        }
        if(platform.equals("arcade") || platform.equals("dos") || !name.toLowerCase(Locale.ROOT).endsWith(".zip")) return raw;
        try(ZipFile z=new ZipFile(raw)){
            ZipEntry entry=cartridge(z);
            if(entry!=null){
                File dest=new File(dir,"cart-"+entryName(entry));
                if(!dest.exists()) atomicCopy(z.getInputStream(entry),dest);
                return dest;
            }
        }
        throw new IOException("压缩包中没有找到可运行的游戏镜像");
    }
    static ZipEntry cartridge(ZipFile zip){
        Enumeration<? extends ZipEntry> entries=zip.entries();
        while(entries.hasMoreElements()){
            ZipEntry entry=entries.nextElement();
            if(!entry.isDirectory()&&entryName(entry).toLowerCase(Locale.ROOT)
                .matches(".+\\.(nes|fds|sfc|smc|fig|md|gen|smd|bin|gba|gbc?|chd|iso|img|pce)"))return entry;
        }
        return null;
    }
    private static String entryName(ZipEntry entry){return new File(entry.getName().replace('\\','/')).getName();}
    static String guess(String name){
        String n=name.toLowerCase(Locale.ROOT);
        if(n.endsWith(".dosz")||n.endsWith(".com")||n.endsWith(".exe"))return "dos";
        if(n.endsWith(".nes"))return "nes";
        if(n.matches(".*\\.(sfc|smc)"))return "snes";
        if(n.matches(".*\\.(md|gen|smd)"))return "md";
        if(n.matches(".*\\.(iso|img|chd|pbp)"))return "psx";
        for(String p:new String[]{"gb","gbc","gba"})if(n.endsWith("."+p))return p;
        return null;
    }
}
