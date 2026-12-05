package io.game4.pocket;

import android.Manifest;
import android.app.*;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothManager;
import android.os.*;
import android.content.*;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.graphics.*;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.provider.OpenableColumns;
import android.text.*;
import android.view.*;
import android.widget.*;
import java.io.*;
import java.util.*;
import org.json.*;

public final class Main extends Activity {
    static final int IMPORT_ROM=10, BLUETOOTH_PERMISSION=11, BLUETOOTH_ENABLE=12, BLUETOOTH_VISIBLE=13, QR_SCAN=14;
    static final int IMPORT_SYSTEM_FILE=30;
    static final int MAX_SEARCH_HISTORY=20;
    static final String SEARCH_HISTORY_KEY="searchHistory";
    JSONObject bluetoothGame;
    boolean bluetoothHost, bluetoothSync;
    String bluetoothInvite;
    BluetoothJoin bluetoothJoin;
    Skin skin;
    ArrayList<JSONObject> games=new ArrayList<>();
    final ArrayList<ArrayList<JSONObject>> categories=new ArrayList<>();
    Artwork artwork;
    SharedPreferences prefs;
    LinearLayout filters,tabs;
    LinearLayout searchHistoryPanel;
    SearchHistoryChips searchHistoryChips;
    TextView clearSearchHistory;
    LinearLayout searchBox;
    TextView clearSearchButton;
    FrameLayout listArea;
    View libraryDivider;
    CategoryPager pager;
    EditText search; TextView backToTop;
    HorizontalScrollView strip;
    final String[] lastPlatform={"","",""};
    final Map<String,ScrollAnchor> browsePositions=new HashMap<>(),searchPositions=new HashMap<>();
    String platform="", query=""; int tab;
    int d(float v){return Math.round(getResources().getDisplayMetrics().density*v);}
    LinearLayout box(boolean vertical){LinearLayout l=new LinearLayout(this);l.setOrientation(vertical?1:0);l.setGravity(Gravity.CENTER_VERTICAL);return l;}
    TextView text(String s,int size,int color,boolean bold){
        TextView t=new TextView(this);t.setText(s);t.setTextSize(size);t.setTextColor(color);
        t.setTypeface(Typeface.create(bold?"sans-serif-medium":"sans-serif",0)); t.setGravity(Gravity.CENTER_VERTICAL);return t;
    }
    void pad(View v,int x,int y){v.setPadding(d(x),d(y),d(x),d(y));}
    GradientDrawable shape(int color,int radius){return Skin.shape(color,d(radius));}
    GradientDrawable outlined(int color,int radius,int border){
        GradientDrawable drawable=shape(color,radius);drawable.setStroke(d(1),border);return drawable;
    }
    TextView button(String label,String desc,Runnable action){
        TextView t=text(label,23,skin.text,true);t.setGravity(Gravity.CENTER);t.setContentDescription(desc);t.setTooltipText(desc);
        t.setBackground(skin.ripple(null,d(8)));t.setFocusable(true);t.setOnClickListener(v->action.run());return t;
    }
    void toolbarButton(LinearLayout bar,String icon,String description,int color,Runnable action){
        ImageButton button=new ImageButton(this);
        button.setImageResource(getResources().getIdentifier(icon,"drawable",getPackageName()));
        button.setScaleType(ImageView.ScaleType.CENTER);
        button.setColorFilter(color);button.setBackground(skin.ripple(null,d(8)));
        button.setContentDescription(description);button.setTooltipText(description);
        button.setOnClickListener(v->action.run());bar.addView(button,d(36),d(48));
    }
    void fill(LinearLayout l,View v){l.addView(v,new LinearLayout.LayoutParams(0,-1,1));}
    public void onCreate(Bundle b){
        skin=Skin.saved(this);skin.applyTheme(this);super.onCreate(b);
        if(b!=null){
            String pending=b.getString("bluetoothGame");
            if(pending!=null)try{bluetoothGame=new JSONObject(pending);}catch(JSONException ignored){}
            bluetoothHost=b.getBoolean("bluetoothHost");
            bluetoothSync=b.getBoolean("bluetoothSync");
            bluetoothInvite=b.getString("bluetoothInvite");
        }
        prefs=getSharedPreferences("library",0);
        try{artwork=new Artwork(this);games=Library.localGames(this);
        }catch(Exception e){throw new IllegalStateException(e);}
        for(int i=0;i<=Library.KEYS.length;i++)categories.add(new ArrayList<>());
        buildLibrary(false,"");
        new Thread(()->{
            try{
                ArrayList<JSONObject> synced=Library.syncedGames(this);
                if(synced.isEmpty())return;
                runOnUiThread(()->{
                    if(isDestroyed())return;
                    HashSet<String> ids=new HashSet<>();
                    for(JSONObject g:games)ids.add(g.optString("id"));
                    for(JSONObject g:synced)if(ids.add(g.optString("id")))games.add(g);
                    refresh();
                });
            }catch(Exception e){runOnUiThread(()->toast("游戏目录读取失败："+e.getMessage()));}
        },"game4-catalog").start();
    }
    void buildLibrary(boolean searching,String searchText){
        skin.applySystemBars(getWindow());
        LinearLayout root=box(true);root.setGravity(Gravity.TOP);root.setBackgroundColor(skin.background);
        root.setFocusableInTouchMode(true);setContentView(root);root.requestFocus();
        LinearLayout bar=box(false);bar.setPadding(d(10),0,d(6),0);bar.setBackgroundColor(skin.surface);
        root.addView(bar,-1,d(60));
        ImageView mark=new ImageView(this);mark.setImageResource(getApplicationInfo().icon);bar.addView(mark,d(34),d(34));
        TextView brand=text("游戏大全",20,skin.text,true);brand.setTypeface(Typeface.DEFAULT_BOLD);
        brand.setPadding(d(6),0,0,0);brand.setMaxLines(1);brand.setEllipsize(TextUtils.TruncateAt.END);
        brand.setAutoSizeTextTypeUniformWithConfiguration(16,20,1,android.util.TypedValue.COMPLEX_UNIT_SP);
        fill(bar,brand);
        toolbarButton(bar,"ic_search","搜索游戏",skin.text,this::toggleSearch);
        toolbarButton(bar,"ic_scan","扫码联机或同步游戏",skin.text,this::scanRoom);
        toolbarButton(bar,"ic_plus","导入文件",skin.text,this::chooseImport);
        toolbarButton(bar,"ic_palette","主题皮肤",skin.accent,this::chooseSkin);
        toolbarButton(bar,"ic_settings","模拟器设置",skin.text,
                ()->startActivity(skin.applyTo(new Intent(this,EmulatorSettings.class))));
        search=new EditText(this);search.setSingleLine();search.setTextColor(skin.text);search.setHintTextColor(skin.muted);
        search.setTextSize(15);search.setHint("输入游戏名称或 ROM 文件名");search.setText(searchText);
        search.setBackgroundColor(Color.TRANSPARENT);pad(search,16,4);
        search.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH);
        search.setOnEditorActionListener((view,actionId,event)->{
            recordSearchHistory(search.getText().toString());
            ((android.view.inputmethod.InputMethodManager)getSystemService(INPUT_METHOD_SERVICE))
                    .hideSoftInputFromWindow(search.getWindowToken(),0);
            return true;
        });
        searchBox=box(false);searchBox.setBackground(outlined(skin.surface,10,skin.accent));
        LinearLayout.LayoutParams searchInputParams=new LinearLayout.LayoutParams(0,-1,1);
        searchBox.addView(search,searchInputParams);
        clearSearchButton=text("×",24,skin.muted,false);clearSearchButton.setGravity(Gravity.CENTER);
        clearSearchButton.setContentDescription("清空搜索词");clearSearchButton.setTooltipText("清空搜索词");
        clearSearchButton.setBackground(skin.ripple(null,d(20)));
        clearSearchBoxButtonVisibility();
        clearSearchButton.setOnClickListener(v->{search.setText("");search.requestFocus();});
        searchBox.addView(clearSearchButton,d(44),-1);
        LinearLayout.LayoutParams searchParams=new LinearLayout.LayoutParams(-1,d(46));
        searchParams.setMargins(d(16),d(8),d(16),0);root.addView(searchBox,searchParams);
        searchBox.setVisibility(searching?View.VISIBLE:View.GONE);
        searchHistoryPanel=box(true);searchHistoryPanel.setGravity(Gravity.TOP);
        searchHistoryPanel.setPadding(d(20),d(22),d(20),d(12));
        searchHistoryPanel.setOnClickListener(v->closeSearch());
        LinearLayout historyHeading=box(false);searchHistoryPanel.addView(historyHeading,-1,d(42));
        TextView historyTitle=text("搜索历史",20,skin.text,true);fill(historyHeading,historyTitle);
        clearSearchHistory=text("清空",14,skin.muted,false);clearSearchHistory.setGravity(Gravity.CENTER);
        clearSearchHistory.setContentDescription("清空搜索历史");
        clearSearchHistory.setPadding(d(12),0,0,0);historyHeading.addView(clearSearchHistory,-2,-1);
        clearSearchHistory.setOnClickListener(v->clearSearchHistory());
        searchHistoryChips=new SearchHistoryChips();
        searchHistoryPanel.addView(searchHistoryChips,new LinearLayout.LayoutParams(-1,-2));
        root.addView(searchHistoryPanel,new LinearLayout.LayoutParams(-1,0,1));
        search.addTextChangedListener(new TextWatcher(){public void beforeTextChanged(CharSequence s,int a,int c,int f){}public void afterTextChanged(Editable e){}public void onTextChanged(CharSequence s,int a,int b,int c){
            String next=s.toString().trim().toLowerCase(Locale.ROOT);
            clearSearchBoxButtonVisibility();
            if(!next.equals(query)){pager.clearPages();searchPositions.clear();query=next;refresh();updateSearchLayout();}
        }});
        strip=new HorizontalScrollView(this);strip.setHorizontalScrollBarEnabled(false);
        root.addView(strip,-1,d(58));filters=box(false);pad(filters,16,0);strip.addView(filters);
        listArea=new FrameLayout(this);root.addView(listArea,new LinearLayout.LayoutParams(-1,0,1));
        pager=new CategoryPager(this,categories.size(),GamePage::new,this::pageSelected);
        listArea.addView(pager,-1,-1);
        backToTop=button("↑","回到顶部",this::scrollToTop);
        backToTop.setTextColor(skin.onAccent);backToTop.setBackground(skin.ripple(shape(skin.accent,24),d(24)));
        backToTop.setElevation(d(5));backToTop.setVisibility(View.INVISIBLE);
        FrameLayout.LayoutParams floating=new FrameLayout.LayoutParams(d(48),d(48),Gravity.BOTTOM|Gravity.RIGHT);
        floating.rightMargin=d(16);floating.bottomMargin=d(16);listArea.addView(backToTop,floating);
        libraryDivider=new View(this);libraryDivider.setBackgroundColor(skin.border);root.addView(libraryDivider,-1,d(1));
        tabs=box(false);pad(tabs,10,5);tabs.setBackgroundColor(skin.surface);root.addView(tabs,-1,d(56));
        buildNavigation();refresh();
        updateSearchLayout();
        strip.post(()->centerFilter(filters.getChildAt(Library.position(platform)+1),false));
    }
    void toggleSearch(){
        if(searchBox.getVisibility()==View.VISIBLE){
            closeSearch();
            return;
        }
        searchBox.setVisibility(View.VISIBLE);
        search.requestFocus();
        updateSearchLayout();
        EditText input=search;
        input.post(()->{
            if(input.isShown()&&input.hasFocus())getSystemService(android.view.inputmethod.InputMethodManager.class)
                    .showSoftInput(input,android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT);
        });
    }
    void closeSearch(){
        recordSearchHistory(search.getText().toString());
        android.view.inputmethod.InputMethodManager keyboard=getSystemService(android.view.inputmethod.InputMethodManager.class);
        keyboard.hideSoftInputFromWindow(search.getWindowToken(),0);
        searchBox.setVisibility(View.GONE);search.setText("");search.clearFocus();
        updateSearchLayout();
    }
    @Override public void onBackPressed(){
        if(searchBox.getVisibility()==View.VISIBLE)closeSearch();
        else super.onBackPressed();
    }
    void updateSearchLayout(){
        if(searchHistoryPanel==null)return;
        boolean searchVisible=searchBox.getVisibility()==View.VISIBLE;
        boolean showHistory=searchVisible&&query.isEmpty();
        searchHistoryPanel.setVisibility(showHistory?View.VISIBLE:View.GONE);
        strip.setVisibility(showHistory?View.GONE:View.VISIBLE);
        listArea.setVisibility(showHistory?View.GONE:View.VISIBLE);
        libraryDivider.setVisibility(searchVisible?View.GONE:View.VISIBLE);
        tabs.setVisibility(searchVisible?View.GONE:View.VISIBLE);
        if(showHistory)renderSearchHistory();
    }
    void clearSearchBoxButtonVisibility(){
        if(clearSearchButton!=null)clearSearchButton.setVisibility(search.length()==0?View.GONE:View.VISIBLE);
    }
    void renderSearchHistory(){
        searchHistoryChips.removeAllViews();
        ArrayList<String> history=searchHistory();
        clearSearchHistory.setVisibility(history.isEmpty()?View.GONE:View.VISIBLE);
        for(String term:history){
            TextView chip=text(term,15,skin.text,false);chip.setGravity(Gravity.CENTER);
            chip.setSingleLine(true);chip.setEllipsize(TextUtils.TruncateAt.END);
            chip.setPadding(d(14),d(8),d(14),d(8));chip.setBackground(shape(skin.raised,18));
            chip.setOnClickListener(v->{
                search.setText(term);search.setSelection(search.length());
                ((android.view.inputmethod.InputMethodManager)getSystemService(INPUT_METHOD_SERVICE))
                        .hideSoftInputFromWindow(search.getWindowToken(),0);
            });
            ViewGroup.MarginLayoutParams chipParams=new ViewGroup.MarginLayoutParams(-2,-2);
            chipParams.setMargins(0,d(5),d(8),d(5));searchHistoryChips.addView(chip,chipParams);
        }
        if(history.isEmpty()){
            TextView empty=text("搜索过的游戏会显示在这里",14,skin.muted,false);
            empty.setPadding(0,d(10),0,d(10));searchHistoryChips.addView(empty);
        }
    }
    void clearSearchHistory(){
        prefs.edit().remove(SEARCH_HISTORY_KEY).apply();
        renderSearchHistory();
    }
    ArrayList<String> searchHistory(){
        ArrayList<String> history=new ArrayList<>();
        try{
            JSONArray saved=new JSONArray(prefs.getString(SEARCH_HISTORY_KEY,"[]"));
            for(int i=0;i<saved.length()&&history.size()<MAX_SEARCH_HISTORY;i++){
                String term=saved.optString(i).trim();
                if(!term.isEmpty()&&!history.contains(term))history.add(term);
            }
        }catch(JSONException ignored){}
        return history;
    }
    void recordSearchHistory(String value){
        String term=value.trim();
        if(term.isEmpty())return;
        ArrayList<String> history=searchHistory();
        for(int i=history.size()-1;i>=0;i--)if(history.get(i).equalsIgnoreCase(term))history.remove(i);
        history.add(0,term);
        while(history.size()>MAX_SEARCH_HISTORY)history.remove(history.size()-1);
        JSONArray saved=new JSONArray();
        for(String item:history)saved.put(item);
        prefs.edit().putString(SEARCH_HISTORY_KEY,saved.toString()).apply();
        renderSearchHistory();
    }
    final class SearchHistoryChips extends ViewGroup {
        SearchHistoryChips(){super(Main.this);}
        @Override protected ViewGroup.LayoutParams generateDefaultLayoutParams(){
            return new MarginLayoutParams(LayoutParams.WRAP_CONTENT,LayoutParams.WRAP_CONTENT);
        }
        @Override public ViewGroup.LayoutParams generateLayoutParams(android.util.AttributeSet attrs){
            return new MarginLayoutParams(getContext(),attrs);
        }
        @Override protected ViewGroup.LayoutParams generateLayoutParams(ViewGroup.LayoutParams params){
            return new MarginLayoutParams(params);
        }
        @Override protected boolean checkLayoutParams(ViewGroup.LayoutParams params){return params instanceof MarginLayoutParams;}
        @Override protected void onMeasure(int widthMeasureSpec,int heightMeasureSpec){
            int width=MeasureSpec.getSize(widthMeasureSpec),available=width-getPaddingLeft()-getPaddingRight();
            int x=0,rowHeight=0,totalHeight=getPaddingTop()+getPaddingBottom();
            for(int i=0;i<getChildCount();i++){
                View child=getChildAt(i);if(child.getVisibility()==GONE)continue;
                MarginLayoutParams lp=(MarginLayoutParams)child.getLayoutParams();
                measureChild(child,widthMeasureSpec,heightMeasureSpec);
                int childWidth=child.getMeasuredWidth()+lp.leftMargin+lp.rightMargin;
                int childHeight=child.getMeasuredHeight()+lp.topMargin+lp.bottomMargin;
                if(x>0&&x+childWidth>available){totalHeight+=rowHeight;x=0;rowHeight=0;}
                x+=childWidth;rowHeight=Math.max(rowHeight,childHeight);
            }
            setMeasuredDimension(resolveSize(width,widthMeasureSpec),resolveSize(totalHeight+rowHeight,heightMeasureSpec));
        }
        @Override protected void onLayout(boolean changed,int left,int top,int right,int bottom){
            int available=right-left-getPaddingLeft()-getPaddingRight(),x=getPaddingLeft(),y=getPaddingTop(),rowHeight=0;
            for(int i=0;i<getChildCount();i++){
                View child=getChildAt(i);if(child.getVisibility()==GONE)continue;
                MarginLayoutParams lp=(MarginLayoutParams)child.getLayoutParams();
                int childWidth=child.getMeasuredWidth()+lp.leftMargin+lp.rightMargin;
                int childHeight=child.getMeasuredHeight()+lp.topMargin+lp.bottomMargin;
                if(x>getPaddingLeft()&&x-getPaddingLeft()+childWidth>available){y+=rowHeight;x=getPaddingLeft();rowHeight=0;}
                int childLeft=x+lp.leftMargin,childTop=y+lp.topMargin;
                child.layout(childLeft,childTop,childLeft+child.getMeasuredWidth(),childTop+child.getMeasuredHeight());
                x+=childWidth;rowHeight=Math.max(rowHeight,childHeight);
            }
        }
    }
    void chooseSkin(){
        ScrollView scroll=new ScrollView(this);
        LinearLayout choices=box(true);pad(choices,20,8);scroll.addView(choices);
        AlertDialog dialog=new AlertDialog.Builder(this).setTitle("主题皮肤").setView(scroll)
                .setNegativeButton("取消",null).create();
        for(Skin choice:Skin.values()){
            boolean selected=choice==skin;
            LinearLayout row=box(false);pad(row,12,0);
            row.setBackground(skin.ripple(outlined(skin.surface,8,selected?skin.accent:skin.border),d(8)));
            row.setContentDescription(choice.title);row.setSelected(selected);row.setFocusable(true);
            LinearLayout.LayoutParams rowParams=new LinearLayout.LayoutParams(-1,d(62));
            rowParams.bottomMargin=d(8);choices.addView(row,rowParams);
            LinearLayout sample=box(false);sample.setGravity(Gravity.CENTER);pad(sample,5,0);
            sample.setBackground(outlined(choice.background,6,choice.border));row.addView(sample,d(62),d(32));
            for(int color:new int[]{choice.raised,choice.accent,choice.secondary}){
                View swatch=new View(this);swatch.setBackground(shape(color,3));
                LinearLayout.LayoutParams params=new LinearLayout.LayoutParams(d(12),d(16));
                params.setMargins(d(2),0,d(2),0);sample.addView(swatch,params);
            }
            TextView name=text(choice.title,16,skin.text,true);
            name.setPadding(d(12),0,0,0);fill(row,name);
            if(selected)row.addView(text("✓",20,skin.accent,true));
            row.setOnClickListener(v->{
                dialog.dismiss();
                if(choice==skin)return;
                pager.clearPages();
                skin=choice;skin.save(this);skin.applyTheme(this);
                buildLibrary(searchBox.getVisibility()==View.VISIBLE,search.getText().toString());
            });
        }
        dialog.show();
    }
    Bitmap art(JSONObject g){
        return artwork.get(g);
    }
    @Override protected void onSaveInstanceState(Bundle out){
        super.onSaveInstanceState(out);
        if(bluetoothGame!=null)out.putString("bluetoothGame",bluetoothGame.toString());
        out.putBoolean("bluetoothHost",bluetoothHost);
        out.putBoolean("bluetoothSync",bluetoothSync);
        if(bluetoothInvite!=null)out.putString("bluetoothInvite",bluetoothInvite);
    }
    @Override protected void onResume(){
        super.onResume();
        HashSet<String> ids=new HashSet<>();
        for(JSONObject game:games)ids.add(game.optString("id"));
        for(JSONObject game:GameTransfer.receivedGames(this))if(ids.add(game.optString("id")))games.add(game);
        refresh();
    }
    protected void onDestroy(){
        if(bluetoothJoin!=null)bluetoothJoin.dismiss();
        if(artwork!=null)try{artwork.close();}catch(IOException ignored){}
        super.onDestroy();
    }
    Intent installedGta(){
        for(String pkg:new String[]{"com.rockstargames.gtavc","com.rockstargames.gtavc.de"}){
            Intent i=getPackageManager().getLaunchIntentForPackage(pkg);if(i!=null)return i;
        }return null;
    }
    void hero(FrameLayout feature,JSONObject g){
        feature.removeAllViews();ImageView cover=new ImageView(this);cover.setImageBitmap(art(g));cover.setScaleType(ImageView.ScaleType.CENTER_CROP);feature.addView(cover,-1,-1);
        View shade=new View(this);shade.setBackground(new GradientDrawable(GradientDrawable.Orientation.BOTTOM_TOP,new int[]{0xf60b1117,0x700b1117,0x000b1117}));feature.addView(shade,-1,-1);
        LinearLayout caption=box(false);caption.setGravity(Gravity.CENTER_VERTICAL);pad(caption,16,10);
        feature.addView(caption,new FrameLayout.LayoutParams(-1,d(70),Gravity.BOTTOM));
        LinearLayout info=box(true);fill(caption,info);
        info.addView(text(Library.label(g.optString("platform")),12,0xfff0f2f4,true));
        TextView title=text(g.optString("title"),23,Color.WHITE,true);
        title.setSingleLine(true);title.setEllipsize(TextUtils.TruncateAt.END);info.addView(title);
        TextView play=button("▶","开始 "+g.optString("title"),()->launch(g));play.setTextColor(skin.onAccent);
        play.setTextSize(18);play.setBackground(skin.ripple(shape(skin.accent,8),d(8)));
        caption.addView(play,d(48),d(48));feature.setOnClickListener(v->launch(g));
    }
    void scrollToTop(){if(pager!=null&&pager.current()!=null)((ListView)pager.current()).setSelectionFromTop(0,0);}
    static final class ScrollAnchor {
        final int row,offset;final String gameId;
        ScrollAnchor(int row,int offset,String gameId){this.row=row;this.offset=offset;this.gameId=gameId;}
    }
    final class GamePage extends ListView {
        final int category;
        final String positionKey;
        final Map<String,ScrollAnchor> positions;
        final TextView section,count,empty;
        final FrameLayout feature;
        final ArrayList<JSONObject> entries;
        final BaseAdapter rows;
        GamePage(int index){
            super(Main.this);category=index;entries=categories.get(index);
            positionKey=tab+"/"+index;
            positions=query.isEmpty()?browsePositions:searchPositions;
            setDivider(null);setSelector(android.R.color.transparent);
            LinearLayout header=box(true);header.setGravity(Gravity.TOP);addHeaderView(header,null,false);
            feature=new FrameLayout(Main.this);feature.setBackground(shape(skin.surface,8));feature.setClipToOutline(true);
            LinearLayout.LayoutParams heroParams=new LinearLayout.LayoutParams(-1,d(184));
            heroParams.setMargins(d(16),0,d(16),0);header.addView(feature,heroParams);
            LinearLayout heading=box(false);pad(heading,18,0);header.addView(heading,-1,d(56));
            section=text("",21,skin.text,true);fill(heading,section);
            count=text("",13,skin.muted,false);heading.addView(count);
            empty=text("",15,skin.muted,false);pad(empty,20,22);header.addView(empty);
            rows=new BaseAdapter(){
                public int getCount(){return entries.size();}
                public Object getItem(int i){return entries.get(i);}
                public long getItemId(int i){return i;}
                public View getView(int i,View old,ViewGroup parent){
                    GameRow row=old instanceof GameRow?(GameRow)old:new GameRow();row.bind(entries.get(i));return row;
                }
            };
            setAdapter(rows);update();restorePosition();
            setOnScrollListener(new OnScrollListener(){
                public void onScrollStateChanged(AbsListView v,int state){}
                public void onScroll(AbsListView v,int first,int count,int total){
                    if(pager.current()==GamePage.this)updateArrow();
                }
            });
            final float[] touchStart=new float[2];
            setOnTouchListener((view,event)->{
                if(searchBox.getVisibility()!=View.VISIBLE||query.isEmpty())return false;
                if(event.getAction()==MotionEvent.ACTION_DOWN){
                    touchStart[0]=event.getX();touchStart[1]=event.getY();
                }else if(event.getAction()==MotionEvent.ACTION_UP){
                    float dx=event.getX()-touchStart[0],dy=event.getY()-touchStart[1];
                    int slop=android.view.ViewConfiguration.get(Main.this).getScaledTouchSlop();
                    if(dx*dx+dy*dy<slop*slop&&pointToPosition((int)event.getX(),(int)event.getY())==INVALID_POSITION)
                        closeSearch();
                }
                return false;
            });
        }
        @Override protected void onDetachedFromWindow(){
            if(getChildCount()>0){
                int row=getFirstVisiblePosition();
                // The bound row identifies the game even if the catalog was reordered.
                View first=getChildAt(0);
                String id=first instanceof GameRow?((GameRow)first).game.optString("id"):"";
                positions.put(positionKey,new ScrollAnchor(row,first.getTop(),id));
            }
            super.onDetachedFromWindow();
        }
        void restorePosition(){
            ScrollAnchor anchor=positions.get(positionKey);
            if(anchor==null)return;
            int row=Math.min(anchor.row,entries.size());
            if(!anchor.gameId.isEmpty()&&(row==0||!anchor.gameId.equals(entries.get(row-1).optString("id")))){
                for(int i=0;i<entries.size();i++){
                    if(anchor.gameId.equals(entries.get(i).optString("id"))){row=i+1;break;}
                }
            }
            setSelectionFromTop(row,anchor.offset);
        }
        void update(){
            boolean show=category==0&&tab==0&&query.isEmpty();
            feature.setVisibility(show?VISIBLE:GONE);
            if(show&&feature.getChildCount()==0)hero(feature,games.get(0));
            section.setText(titles[tab]);count.setText(entries.size()+" 款");
            empty.setVisibility(entries.isEmpty()?VISIBLE:GONE);
            if(entries.isEmpty())empty.setText(!query.isEmpty()?"没有匹配的游戏":tab==1?"点游戏旁的星标即可收藏":tab==2?"玩过的游戏会出现在这里":"该平台暂无游戏");
            rows.notifyDataSetChanged();
        }
    }
    void updateArrow(){
        View page=pager.current();
        backToTop.setVisibility(page!=null&&page.canScrollVertically(-1)?View.VISIBLE:View.INVISIBLE);
    }
    final class GameRow extends LinearLayout {
        final ImageView cover;final TextView title,subtitle,star,room;JSONObject game;
        GameRow(){
            super(Main.this);setGravity(Gravity.CENTER_VERTICAL);pad(this,16,5);setLayoutParams(new AbsListView.LayoutParams(-1,d(72)));
            setBackground(skin.ripple(null,d(8)));
            cover=new ImageView(Main.this);cover.setScaleType(ImageView.ScaleType.CENTER_CROP);cover.setBackground(shape(skin.raised,6));cover.setClipToOutline(true);addView(cover,d(72),d(54));
            LinearLayout names=box(true);pad(names,12,0);fill(this,names);
            title=text("",16,skin.text,true);title.setMaxLines(2);title.setEllipsize(TextUtils.TruncateAt.END);names.addView(title);
            subtitle=text("",12,skin.muted,false);names.addView(subtitle);
            room=button("联机","联机",()->chooseRoom(game));room.setTextSize(13);room.setTextColor(skin.accent);addView(room,d(48),-1);
            star=button("☆","收藏",this::toggleFavorite);addView(star,d(48),-1);
            setOnClickListener(v->launch(game));
        }
        void bind(JSONObject item){
            game=item;String p=game.optString("platform");
            cover.setImageBitmap(art(game));title.setText(game.optString("title"));
            subtitle.setText(p.equals("android")?(installedGta()==null?"Android · 前往商店":"Android · 已安装"):Library.label(p));
            room.setVisibility(Library.canSync(p)?View.VISIBLE:View.GONE);
            String action=LinkRoom.supports(p)?"联机":"同步";
            room.setText(action);
            room.setContentDescription(action+" "+game.optString("title"));
            room.setTooltipText(action);
            showFavorite(prefs.getBoolean("fav"+game.optString("id"),false));
        }
        void showFavorite(boolean fav){
            String action=fav?"取消收藏":"收藏";star.setText(fav?"★":"☆");star.setTextColor(fav?skin.accent:skin.muted);
            star.setSelected(fav);star.setContentDescription(action+" "+game.optString("title"));star.setTooltipText(action);
        }
        void toggleFavorite(){
            String key="fav"+game.optString("id");boolean fav=!prefs.getBoolean(key,false);
            prefs.edit().putBoolean(key,fav).apply();showFavorite(fav);
            if(tab==1)refresh();else for(int i=0;i<pager.getChildCount();i++)((GamePage)pager.getChildAt(i)).rows.notifyDataSetChanged();
        }
    }
    final String[] titles={"游戏库","我的收藏","最近游玩"};
    void buildNavigation(){
        for(int i=-1;i<Library.KEYS.length;i++){
            String key=i<0?"":Library.KEYS[i];TextView chip=text(i<0?"全部":Library.NAMES[i],13,skin.muted,true);
            pad(chip,13,0);chip.setGravity(Gravity.CENTER);chip.setTag(key);
            LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-2,d(40));lp.rightMargin=d(6);filters.addView(chip,lp);
            chip.setFocusable(true);chip.setOnClickListener(this::selectFilter);
        }
        String[] labels={"▦  游戏库","☆  收藏","◷  最近"};
        for(int i=0;i<labels.length;i++){final int n=i;TextView t=button(labels[i],titles[i],()->{
            if(tab!=n){pager.clearPages();tab=n;platform=lastPlatform[n];refresh();}
        });t.setTextSize(14);
            LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(0,-1,1);
            lp.setMargins(d(3),0,d(3),0);tabs.addView(t,lp);
        }
    }
    void selectFilter(View chip){pager.select(filters.indexOfChild(chip),true);}
    void pageSelected(int index){
        View chip=filters.getChildAt(index);
        String key=(String)chip.getTag();
        platform=key;lastPlatform[tab]=key;
        for(int i=0;i<filters.getChildCount();i++){
            TextView t=(TextView)filters.getChildAt(i);boolean active=i==index;
            t.setSelected(active);t.setTextColor(active?skin.onAccent:skin.text);
            GradientDrawable chipShape=active?shape(skin.accent,8):outlined(skin.surface,8,skin.border);
            t.setBackground(skin.ripple(chipShape,d(8)));
        }
        centerFilter(chip,true);
        updateArrow();
    }
    void centerFilter(View chip,boolean animate){
        int x=chip.getLeft()-(strip.getWidth()-chip.getWidth())/2;
        if(animate)strip.smoothScrollTo(x,0);else strip.scrollTo(x,0);
    }
    void refresh(){
        if(pager==null)return;
        for(ArrayList<JSONObject> group:categories)group.clear();
        for(JSONObject g:games){
            String id=g.optString("id");
            if(tab==1&&!prefs.getBoolean("fav"+id,false)||tab==2&&!prefs.contains("recent"+id))continue;
            if(!query.isEmpty()&&!(g.optString("title")+" "+g.optString("file")).toLowerCase(Locale.ROOT).contains(query))continue;
            categories.get(0).add(g);
            int category=Library.position(g.optString("platform"))+1;
            if(category>0)categories.get(category).add(g);
        }
        if(tab==2)for(ArrayList<JSONObject> group:categories)
            Collections.sort(group,(a,b)->Long.compare(prefs.getLong("recent"+b.optString("id"),0),prefs.getLong("recent"+a.optString("id"),0)));
        for(int i=0;i<pager.getChildCount();i++)((GamePage)pager.getChildAt(i)).update();
        pager.select(Library.position(platform)+1,false);
        for(int i=0;i<tabs.getChildCount();i++){
            TextView t=(TextView)tabs.getChildAt(i);boolean active=i==tab;
            t.setSelected(active);t.setTextColor(active?skin.accent:skin.muted);
            t.setBackground(skin.ripple(active?shape(skin.raised,8):null,d(8)));
        }
    }
    void launch(JSONObject g){
        Intent intent=new Intent(this,Player.class).putExtra("game",g.toString());
        if("android".equals(g.optString("platform"))){
            intent=installedGta();
            if(intent==null){
                try{startActivity(new Intent(Intent.ACTION_VIEW,Uri.parse("market://details?id=com.rockstargames.gtavc")).setPackage("com.android.vending"));}
                catch(ActivityNotFoundException e){try{startActivity(new Intent(Intent.ACTION_VIEW,Uri.parse("https://play.google.com/store/apps/details?id=com.rockstargames.gtavc")));}catch(ActivityNotFoundException noBrowser){toast("此设备没有可打开商店页面的应用");}}
                return;
            }
        }
        launchPlayer(g,intent);
    }
    void launchPlayer(JSONObject g,Intent intent){
        prefs.edit().putLong("recent"+g.optString("id"),System.currentTimeMillis()).apply();refresh();
        if(intent.getComponent()!=null&&Player.class.getName().equals(intent.getComponent().getClassName()))skin.applyTo(intent);
        startActivity(intent);
    }
    void chooseRoom(JSONObject g){
        if(!LinkRoom.supports(g.optString("platform"))){chooseSync(g);return;}
        new AlertDialog.Builder(this).setTitle(g.optString("title")+" · 联机")
            .setItems(new String[]{"服务器创建房间","Wi‑Fi 创建房间（1P）","蓝牙创建房间（1P）","扫码加入房间（2P）","同步游戏"},(dialog,choice)->{
                Intent intent=new Intent(this,Player.class).putExtra("game",g.toString());
                if(choice==0)createOnlineRoom(g);
                else if(choice==1)launchPlayer(g,intent.putExtra("room",LinkRoom.HOST));
                else if(choice==2)bluetoothRoom(g,true,false,null);
                else if(choice==3)scanRoom();
                else chooseSync(g);
            }).setNegativeButton("取消",null).show();
    }
    void createOnlineRoom(JSONObject game){
        LinearLayout fields=box(true);pad(fields,24,8);
        EditText endpoint=new EditText(this);
        endpoint.setSingleLine(true);
        endpoint.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_VARIATION_URI);
        endpoint.setHint("http://电脑局域网地址:2567");
        endpoint.setText(prefs.getString("colyseusUrl",""));
        fields.addView(endpoint,-1,-2);
        EditText timeout=new EditText(this);
        timeout.setId(View.generateViewId());
        timeout.setSingleLine(true);
        timeout.setInputType(InputType.TYPE_CLASS_NUMBER);
        timeout.setText(Integer.toString(prefs.getInt(OnlineRoom.INPUT_TIMEOUT_EXTRA,OnlineRoom.DEFAULT_INPUT_TIMEOUT_MS)));
        TextView timeoutLabel=text("输入超时（毫秒）",14,skin.text,false);
        timeoutLabel.setLabelFor(timeout.getId());
        fields.addView(timeoutLabel,-1,-2);
        fields.addView(timeout,-1,-2);
        AlertDialog dialog=new AlertDialog.Builder(this).setTitle("服务器地址")
            .setMessage("输入 Colyseus 服务器地址。两台设备同在局域网时，请使用服务器的局域网地址。")
            .setView(fields).setPositiveButton("创建",null).setNegativeButton("取消",null).create();
        dialog.setOnShowListener(d->dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v->{
            String url=endpoint.getText().toString().trim();
            if(!OnlineRoom.validEndpoint(url)){endpoint.setError("请输入有效的 http:// 或 https:// 服务器地址");return;}
            int millis;
            try{millis=Integer.parseInt(timeout.getText().toString());}catch(NumberFormatException e){millis=0;}
            if(!OnlineRoom.validInputTimeout(millis)){
                timeout.setError("请输入 "+OnlineRoom.MIN_INPUT_TIMEOUT_MS+" 到 "+OnlineRoom.MAX_INPUT_TIMEOUT_MS+" 毫秒");
                return;
            }
            prefs.edit().putString("colyseusUrl",url).putInt(OnlineRoom.INPUT_TIMEOUT_EXTRA,millis).apply();
            dialog.dismiss();
            Intent intent=new Intent(this,Player.class).putExtra("game",game.toString()).putExtra("online",true)
                .putExtra("serverUrl",url).putExtra("room",LinkRoom.HOST).putExtra(OnlineRoom.INPUT_TIMEOUT_EXTRA,millis);
            launchPlayer(game,intent);
        }));
        dialog.show();
    }
    void scanRoom(){startActivityForResult(new Intent(this,QrScanner.class),QR_SCAN);}
    void chooseSync(JSONObject game){
        new AlertDialog.Builder(this).setTitle("同步游戏 · "+game.optString("title"))
            .setItems(new String[]{"Wi‑Fi 发送","蓝牙发送","扫码接收"},(dialog,choice)->{
                if(choice==0)openGameSync(game,null,null);
                else if(choice==1)bluetoothRoom(game,true,true,null);
                else scanRoom();
            }).setNegativeButton("取消",null).show();
    }
    void openGameSync(JSONObject game,String invite,String bluetoothDevice){
        Intent intent=new Intent(this,GameSync.class).putExtra("invite",invite).putExtra("roomDevice",bluetoothDevice);
        if(game!=null)intent.putExtra("game",game.toString());
        if(bluetoothDevice!=null)intent.putExtra("bluetooth",true);
        startActivity(skin.applyTo(intent));
    }
    BluetoothAdapter bluetoothAdapter(){
        BluetoothManager manager=getSystemService(BluetoothManager.class);
        return manager==null?null:manager.getAdapter();
    }
    boolean granted(String permission){return checkSelfPermission(permission)==PackageManager.PERMISSION_GRANTED;}
    String discoveryPermission(){return Build.VERSION.SDK_INT>=31?Manifest.permission.BLUETOOTH_SCAN:Manifest.permission.ACCESS_FINE_LOCATION;}
    void bluetoothRoom(JSONObject game,boolean host,boolean sync,String invite){
        if(bluetoothAdapter()==null){toast("此设备不支持蓝牙");return;}
        bluetoothGame=game;bluetoothHost=host;
        bluetoothSync=sync;bluetoothInvite=invite;
        ArrayList<String> missing=new ArrayList<>();
        if(Build.VERSION.SDK_INT>=31&&!granted(Manifest.permission.BLUETOOTH_CONNECT))missing.add(Manifest.permission.BLUETOOTH_CONNECT);
        String permission=host?Manifest.permission.BLUETOOTH_ADVERTISE:discoveryPermission();
        if((!host||Build.VERSION.SDK_INT>=31)&&!granted(permission))missing.add(permission);
        if(missing.isEmpty())continueBluetooth();
        else requestPermissions(missing.toArray(new String[0]),BLUETOOTH_PERMISSION);
    }
    void continueBluetooth(){
        if(bluetoothGame==null&&bluetoothInvite==null)return;
        if(Build.VERSION.SDK_INT>=31&&(!granted(Manifest.permission.BLUETOOTH_CONNECT)
                ||(bluetoothHost&&!granted(Manifest.permission.BLUETOOTH_ADVERTISE))
                ||(!bluetoothHost&&!granted(Manifest.permission.BLUETOOTH_SCAN)))){
            clearBluetooth();toast("蓝牙连接需要「附近设备」权限");
            return;
        }
        BluetoothAdapter adapter=bluetoothAdapter();
        if(adapter==null){clearBluetooth();toast("此设备不支持蓝牙");return;}
        try{
            if(!adapter.isEnabled()){
                startActivityForResult(new Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE),BLUETOOTH_ENABLE);
            }else if(bluetoothHost){
                startActivityForResult(new Intent(BluetoothAdapter.ACTION_REQUEST_DISCOVERABLE)
                    .putExtra(BluetoothAdapter.EXTRA_DISCOVERABLE_DURATION,180),BLUETOOTH_VISIBLE);
            }else{
                JSONObject game=bluetoothGame;
                String payload=bluetoothInvite;
                RoomCode invite=RoomCode.parse(payload);
                clearBluetooth();
                bluetoothJoin=new BluetoothJoin(this,adapter,granted(discoveryPermission()),invite.target,invite.code,(device,code)->{
                    if(invite.key!=null)openGameSync(null,payload,device);
                    else launchPlayer(game,bluetoothIntent(game,LinkRoom.JOIN)
                            .putExtra("roomDevice",device).putExtra("roomCode",code));
                });
                bluetoothJoin.show();
            }
        }catch(ActivityNotFoundException|SecurityException|JSONException e){
            if(bluetoothJoin!=null)bluetoothJoin.dismiss();
            clearBluetooth();toast("无法启动蓝牙连接");
        }
    }
    Intent bluetoothIntent(JSONObject game,String role){
        return new Intent(this,Player.class).putExtra("game",game.toString())
            .putExtra("bluetooth",true).putExtra("room",role);
    }
    void clearBluetooth(){bluetoothGame=null;bluetoothInvite=null;}
    void bluetoothResult(int request,int result){
        if(bluetoothGame==null&&bluetoothInvite==null)return;
        if(request==BLUETOOTH_ENABLE){
            BluetoothAdapter adapter=bluetoothAdapter();
            if(result==RESULT_OK&&adapter!=null&&adapter.isEnabled())continueBluetooth();
            else {clearBluetooth();toast("蓝牙尚未开启");}
            return;
        }
        JSONObject game=bluetoothGame;
        clearBluetooth();
        if(result>0&&game!=null){
            if(bluetoothSync)startActivity(skin.applyTo(new Intent(this,GameSync.class)
                    .putExtra("game",game.toString()).putExtra("bluetooth",true)));
            else launchPlayer(game,bluetoothIntent(game,LinkRoom.HOST));
        }
    }
    @Override public void onRequestPermissionsResult(int request,String[] permissions,int[] results){
        super.onRequestPermissionsResult(request,permissions,results);
        if(request==BLUETOOTH_PERMISSION)continueBluetooth();
    }
    void joinRoom(JSONObject g,Intent intent){
        LinearLayout fields=box(true);pad(fields,24,8);
        EditText address=new EditText(this);
        address.setSingleLine(true);
        address.setInputType(InputType.TYPE_CLASS_PHONE);
        address.setHint("房主的 IPv4 地址");
        fields.addView(address,-1,-2);
        EditText code=new EditText(this);
        code.setSingleLine(true);
        code.setInputType(InputType.TYPE_CLASS_NUMBER);
        code.setFilters(new InputFilter[]{new InputFilter.LengthFilter(6)});
        code.setHint("6 位房间码");
        fields.addView(code,-1,-2);
        AlertDialog join=new AlertDialog.Builder(this).setTitle("加入房间（2P）").setView(fields)
            .setPositiveButton("加入",null).setNegativeButton("取消",null).create();
        join.setOnShowListener(d->join.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v->{
            java.net.InetAddress ip=LinkRoom.ipv4(address.getText().toString().trim());
            String pin=code.getText().toString();
            if(ip==null){address.setError("请输入局域网 IPv4 地址");return;}
            if(!pin.matches("[1-9][0-9]{5}")){code.setError("请输入 6 位房间码");return;}
            join.dismiss();
            intent.putExtra("roomAddress",ip.getHostAddress());
            launchPlayer(g,intent.putExtra("room",LinkRoom.JOIN).putExtra("roomCode",Integer.parseInt(pin)));
        }));
        join.show();
    }
    void chooseImport(){
        new AlertDialog.Builder(this).setTitle("导入文件")
            .setItems(new String[]{"游戏 ROM","核心系统文件（BIOS）"},(dialog,which)->{
                if(which==0){pick(IMPORT_ROM);return;}
                new AlertDialog.Builder(this).setTitle("选择模拟器核心")
                    .setItems(Arrays.copyOf(Library.NAMES,Library.CORES.length),(selection,platform)->pick(IMPORT_SYSTEM_FILE+platform))
                    .setNegativeButton("取消",null).show();
            }).setNegativeButton("取消",null).show();
    }
    void pick(int request){
        Intent intent=new Intent(Intent.ACTION_OPEN_DOCUMENT).setType("*/*").addCategory(Intent.CATEGORY_OPENABLE);
        startActivityForResult(intent,request);
    }
    protected void onActivityResult(int req,int result,Intent data){super.onActivityResult(req,result,data);
        if(req==QR_SCAN&&result==RESULT_OK&&data!=null){
            try{
                String payload=data.getStringExtra("invite");
                RoomCode invite=RoomCode.parse(payload);
                if(invite.online){
                    JSONObject game=null;
                    for(JSONObject candidate:games)if(invite.platform.equals(candidate.optString("platform"))
                            &&invite.file.equals(candidate.optString("file"))){
                        game=candidate;
                        if(invite.id.equals(candidate.optString("id")))break;
                    }
                    if(game==null){toast("服务器房间中的游戏不在本机游戏库中");return;}
                    prefs.edit().putString("colyseusUrl",invite.target).apply();
                    Intent intent=new Intent(this,Player.class).putExtra("game",game.toString()).putExtra("online",true)
                        .putExtra("serverUrl",invite.target).putExtra("matchId",invite.matchId).putExtra("room",LinkRoom.JOIN)
                        .putExtra(OnlineRoom.INPUT_TIMEOUT_EXTRA,invite.inputTimeoutMs);
                    launchPlayer(game,intent);
                    return;
                }
                if(invite.key!=null){
                    if(invite.bluetooth)bluetoothRoom(null,false,invite.sync,payload);
                    else openGameSync(null,payload,null);
                    return;
                }
                JSONObject game=null;
                for(JSONObject candidate:games)if(invite.platform.equals(candidate.optString("platform"))
                        &&invite.file.equals(candidate.optString("file"))){
                    game=candidate;
                    if(invite.id.equals(candidate.optString("id")))break;
                }
                if(game==null){toast("旧版房间需要双方先安装同一游戏");return;}
                if(!invite.bluetooth){
                    Intent intent=new Intent(this,Player.class).putExtra("game",game.toString())
                        .putExtra("room",LinkRoom.JOIN).putExtra("roomAddress",invite.target).putExtra("roomCode",invite.code);
                    launchPlayer(game,intent);
                }else bluetoothRoom(game,false,false,payload);
            }catch(Exception e){toast("二维码无效或游戏版本不匹配");}
            return;
        }
        if(req==BLUETOOTH_ENABLE||req==BLUETOOTH_VISIBLE){bluetoothResult(req,result);return;}
        int systemPlatform=req-IMPORT_SYSTEM_FILE;
        boolean systemFile=systemPlatform>=0&&systemPlatform<Library.CORES.length;
        if((req!=IMPORT_ROM&&!systemFile)||result!=RESULT_OK||data==null||data.getData()==null)return;
        Uri uri=data.getData();String filename=null;
        try(Cursor c=getContentResolver().query(uri,new String[]{OpenableColumns.DISPLAY_NAME},null,null,null)){if(c!=null&&c.moveToFirst())filename=c.getString(0);}catch(Exception ignored){}
        if(filename==null||filename.isEmpty()||filename.contains("/")||filename.contains("\\")||filename.startsWith(".")){toast("无法读取文件名");return;}
        final String name=filename;
        if(systemFile){
            String core=Library.CORES[systemPlatform];
            new Thread(()->{
                try {
                    Library.importCoreSystemFile(this,core,name,uri);
                    runOnUiThread(()->toast("已导入系统文件 "+name));
                } catch(IOException|SecurityException e){runOnUiThread(()->toast("导入失败："+e.getMessage()));}
            }).start();
            return;
        }
        new Thread(()->{String guess=Library.guess(name), title=name.replaceFirst("\\.[^.]+$","");
            try{JSONArray a=new JSONArray(Library.read(getAssets().open("index.json")));for(int i=0;i<a.length();i++){JSONArray g=a.getJSONArray(i);if(name.equalsIgnoreCase(g.getString(0))){guess=g.getString(1);title=g.getString(2);break;}}}catch(Exception ignored){}
            final int selected=guess==null?-1:Library.position(guess);final String label=title;
            runOnUiThread(()->new AlertDialog.Builder(this).setTitle("选择游戏平台").setSingleChoiceItems(Arrays.copyOf(Library.NAMES,Library.CORES.length),selected,(dialog,which)->{dialog.dismiss();importGame(uri,name,label,Library.KEYS[which]);}).setNegativeButton("取消",null).show());
        }).start();
    }
    void importGame(Uri uri,String name,String title,String platform){
        for(JSONObject g:games)if(name.equalsIgnoreCase(g.optString("file"))&&platform.equals(g.optString("platform"))){toast("游戏库中已有此游戏");return;}
        ProgressDialog progress=ProgressDialog.show(this,"正在导入",name,true,false);
        new Thread(()->{try{
            String id=UUID.randomUUID().toString();File f=new File(getFilesDir(),"games/"+id+"/"+name);
            Library.atomicCopy(getContentResolver().openInputStream(uri),f);
            JSONObject g=new JSONObject().put("id",id).put("file",name).put("title",title).put("platform",platform);
            JSONArray imported=new JSONArray(prefs.getString("imports","[]"));imported.put(g);
            if(!prefs.edit().putString("imports",imported.toString()).commit())throw new IOException("存储空间不足");
            runOnUiThread(()->{progress.dismiss();games.add(g);pager.clearPages();tab=0;this.platform=platform;search.setText("");refresh();toast("已导入 "+title);});
        }catch(Exception e){runOnUiThread(()->{progress.dismiss();toast("导入失败："+e.getMessage());});}}).start();
    }
    void toast(String s){Toast.makeText(this,s,Toast.LENGTH_SHORT).show();}
}
