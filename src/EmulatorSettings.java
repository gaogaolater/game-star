package io.game4.pocket;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.SharedPreferences;
import android.content.pm.ActivityInfo;
import android.graphics.Typeface;
import android.os.Bundle;
import android.view.*;
import android.widget.*;
import java.util.Arrays;

public final class EmulatorSettings extends Activity {
    private static final String[] RATIOS={"核心原始比例","4:3","16:9"};
    private Skin skin;
    private SharedPreferences prefs;
    private LinearLayout body;
    private Player player;
    private String[][] options={};
    private boolean coreTab;

    public void onCreate(Bundle state){
        skin=Skin.fromIntent(getIntent());
        skin.applyTheme(this);
        super.onCreate(state);
        prefs=getSharedPreferences("controls",0);
        String game=getIntent().getStringExtra("game");
        if(game!=null && Player.current!=null && game.equals(Player.current.id)) player=Player.current;
        setRequestedOrientation(player==null?ActivityInfo.SCREEN_ORIENTATION_PORTRAIT:player.getRequestedOrientation());
        skin.applySystemBars(getWindow());
        LinearLayout root=column();root.setBackgroundColor(skin.background);setContentView(root);
        LinearLayout bar=new LinearLayout(this);bar.setGravity(Gravity.CENTER_VERTICAL);root.addView(bar,-1,dp(56));
        bar.setBackgroundColor(skin.surface);
        TextView back=label("‹",32,skin.text);back.setGravity(Gravity.CENTER);back.setContentDescription("返回");
        back.setBackground(skin.ripple(null,dp(8)));back.setFocusable(true);
        back.setOnClickListener(v->finish());bar.addView(back,dp(52),-1);
        TextView heading=label("模拟器设置",22,skin.text);heading.setTypeface(Typeface.DEFAULT_BOLD);bar.addView(heading);
        coreTab=player!=null && state!=null && state.getBoolean("core");
        if(player!=null){
            RadioGroup tabs=new RadioGroup(this);tabs.setOrientation(LinearLayout.HORIZONTAL);tabs.setPadding(dp(16),0,0,0);
            RadioButton current=new RadioButton(this), common=new RadioButton(this);
            current.setId(View.generateViewId());common.setId(View.generateViewId());
            current.setText("当前核心");common.setText("通用设置");
            tabs.addView(common);tabs.addView(current);root.addView(tabs);
            tabs.check(coreTab?current.getId():common.getId());
            tabs.setOnCheckedChangeListener((g,id)->{coreTab=id==current.getId();render();});
        }
        body=column();root.addView(body,-1,-1);
        if(player!=null) player.worker.post(()->{
            String[][] rows=Player.listOptions();
            runOnUiThread(()->{if(!isDestroyed()){options=rows;if(coreTab)render();}});
        });
        render();
    }
    protected void onSaveInstanceState(Bundle state){super.onSaveInstanceState(state);state.putBoolean("core",coreTab);}
    private int dp(int value){return Math.round(value*getResources().getDisplayMetrics().density);}
    private LinearLayout column(){LinearLayout col=new LinearLayout(this);col.setOrientation(LinearLayout.VERTICAL);return col;}
    private TextView label(String s,int size,int color){
        TextView t=new TextView(this);t.setText(s);t.setTextSize(size);t.setTextColor(color);return t;
    }
    private void section(LinearLayout parent,String title){
        TextView heading=label(title,15,skin.accent);heading.setTypeface(Typeface.DEFAULT_BOLD);
        heading.setPadding(dp(16),dp(16),dp(16),dp(8));parent.addView(heading);
    }
    private void render(){
        body.removeAllViews();
        if(coreTab){showCore();return;}
        ScrollView scroll=new ScrollView(this);body.addView(scroll);
        LinearLayout form=column();scroll.addView(form);
        section(form,"画面");
        String[] directions={"横屏","竖屏"};
        choiceRow(form,"游戏方向",directions,prefs.getBoolean("portrait",false)?1:0,
                n->prefs.edit().putBoolean("portrait",n==1).apply());
        choiceRow(form,"画面比例",RATIOS,prefs.getInt("ratio",0),n->prefs.edit().putInt("ratio",n).apply());
        section(form,"虚拟按键");
        opacity(form,"横屏按键不透明度","opacity",58);
        opacity(form,"竖屏按键不透明度","portraitOpacity",100);
        section(form,"声音");
        Switch mute=new Switch(this);mute.setText("游戏静音");mute.setTextColor(skin.text);mute.setChecked(prefs.getBoolean("mute",false));
        mute.setPadding(dp(16),0,dp(16),0);form.addView(mute,-1,dp(52));
        mute.setOnCheckedChangeListener((v,on)->prefs.edit().putBoolean("mute",on).apply());
    }
    private interface Selection {void set(int index);}
    private void choiceRow(LinearLayout form,String title,String[] values,int selected,Selection action){
        LinearLayout row=new LinearLayout(this);row.setGravity(Gravity.CENTER_VERTICAL);row.setPadding(dp(16),0,dp(16),0);
        row.addView(label(title,17,skin.text),new LinearLayout.LayoutParams(0,-2,1));
        TextView value=label(values[selected]+"  ›",16,skin.muted);row.addView(value);form.addView(row,-1,dp(52));
        row.setBackground(skin.ripple(null,dp(8)));
        row.setFocusable(true);row.setTag(selected);
        row.setOnClickListener(v->new AlertDialog.Builder(this).setTitle(title)
            .setSingleChoiceItems(values,(Integer)row.getTag(),(d,n)->{
                action.set(n);value.setText(values[n]+"  ›");row.setTag(n);d.dismiss();
            }).setNegativeButton("取消",null).show());
    }
    private void opacity(LinearLayout form,String title,String key,int fallback){
        int saved=prefs.getInt(key,fallback);
        TextView text=label(title+"  "+saved+"%",16,skin.text);text.setPadding(dp(16),dp(6),dp(16),0);form.addView(text);
        SeekBar slider=new SeekBar(this);slider.setMin(15);slider.setMax(100);slider.setProgress(saved);
        slider.setContentDescription(title);form.addView(slider,-1,dp(44));
        slider.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener(){
            public void onStartTrackingTouch(SeekBar b){}
            public void onStopTrackingTouch(SeekBar b){}
            public void onProgressChanged(SeekBar b,int progress,boolean user){
                text.setText(title+"  "+progress+"%");if(user)prefs.edit().putInt(key,progress).apply();
            }
        });
    }
    private void showCore(){
        section(body,Library.label(player.platform)+"  ·  "+player.core);
        if(options.length==0){section(body,"当前核心暂无可调选项");return;}
        ListView list=new ListView(this);body.addView(list,-1,-1);
        BaseAdapter adapter=new BaseAdapter(){
            public int getCount(){return options.length;}
            public Object getItem(int i){return options[i];}
            public long getItemId(int i){return i;}
            public View getView(int i,View old,ViewGroup parent){
                View row=old==null?getLayoutInflater().inflate(android.R.layout.simple_list_item_2,parent,false):old;
                ((TextView)row.findViewById(android.R.id.text1)).setText(options[i][1]);
                ((TextView)row.findViewById(android.R.id.text2)).setText(options[i][2]);
                return row;
            }
        };
        list.setAdapter(adapter);
        list.setOnItemClickListener((parent,v,i,id)->{
            String[] option=options[i],values=Arrays.copyOfRange(option,3,option.length);
            new AlertDialog.Builder(this).setTitle(option[1])
                .setSingleChoiceItems(values,Arrays.asList(values).indexOf(option[2]),(dialog,n)->{
                    dialog.dismiss();String value=values[n];
                    player.worker.post(()->{
                        boolean applied=Player.selectOption(option[0],value);
                        boolean saved=applied && Player.corePrefs.edit().putString(option[0],value).commit();
                        runOnUiThread(()->{
                            if(isDestroyed())return;
                            if(applied){option[2]=value;adapter.notifyDataSetChanged();}
                            if(!saved)Toast.makeText(this,"选项未能保存",Toast.LENGTH_SHORT).show();
                        });
                    });
                }).setNegativeButton("取消",null).show();
        });
    }
}
