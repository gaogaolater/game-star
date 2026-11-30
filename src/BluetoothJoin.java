package io.game4.pocket;

import android.app.AlertDialog;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Build;
import android.text.InputFilter;
import android.text.InputType;
import android.view.WindowManager;
import android.widget.ArrayAdapter;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.function.BiConsumer;

final class BluetoothJoin {
    private final Main activity;
    private final BluetoothAdapter bluetooth;
    private final boolean canScan;
    private final BiConsumer<String,Integer> onJoin;
    private final String expectedName;
    private final int inviteCode;
    private final ArrayList<BluetoothDevice> devices=new ArrayList<>();
    private final ArrayAdapter<String> names;
    private final AlertDialog dialog;
    private final EditText code;
    private final TextView status;
    private final ListView list;
    private boolean registered,scanning;

    BluetoothJoin(Main activity,BluetoothAdapter bluetooth,boolean canScan,BiConsumer<String,Integer> onJoin){
        this(activity,bluetooth,canScan,null,0,onJoin);
    }

    BluetoothJoin(Main activity,BluetoothAdapter bluetooth,boolean canScan,String expectedName,int inviteCode,
                  BiConsumer<String,Integer> onJoin){
        this.activity=activity;
        this.bluetooth=bluetooth;
        this.canScan=canScan;
        this.onJoin=onJoin;
        this.expectedName=expectedName;
        this.inviteCode=inviteCode;

        LinearLayout fields=activity.box(true);
        activity.pad(fields,24,8);
        status=new TextView(activity);
        status.setAccessibilityLiveRegion(TextView.ACCESSIBILITY_LIVE_REGION_POLITE);
        fields.addView(status,-1,-2);

        names=new ArrayAdapter<>(activity,android.R.layout.simple_list_item_single_choice);
        list=new ListView(activity);
        list.setAdapter(names);
        list.setChoiceMode(ListView.CHOICE_MODE_SINGLE);
        list.setContentDescription("房主设备");
        fields.addView(list,-1,activity.d(120));

        code=new EditText(activity);
        code.setSingleLine(true);
        code.setInputType(InputType.TYPE_CLASS_NUMBER);
        code.setFilters(new InputFilter[]{new InputFilter.LengthFilter(6)});
        code.setHint("6 位房间码");
        if(inviteCode!=0)code.setText(String.valueOf(inviteCode));
        fields.addView(code,-1,-2);

        AlertDialog.Builder builder=new AlertDialog.Builder(activity).setTitle("蓝牙加入房间")
            .setView(fields).setPositiveButton("加入",null).setNegativeButton("取消",null);
        if(canScan)builder.setNeutralButton("重新搜索",null);
        dialog=builder.create();
        fields.setFocusableInTouchMode(true);
        fields.requestFocus();
        dialog.setOnDismissListener(d->{
            stopSearch();
            if(activity.bluetoothJoin==this)activity.bluetoothJoin=null;
        });
    }

    void show(){
        dialog.show();
        dialog.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN
            |WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(false);
        list.setOnItemClickListener((parent,view,position,id)->dialog.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(true));
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v->join());
        if(canScan)dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener(v->search());
        search();
    }

    void dismiss(){
        stopSearch();
        dialog.dismiss();
    }

    private final BroadcastReceiver discovery=new BroadcastReceiver(){
        @Override public void onReceive(Context context,Intent intent){
            if(!scanning)return;
            if(BluetoothDevice.ACTION_FOUND.equals(intent.getAction())){
                BluetoothDevice device=Build.VERSION.SDK_INT>=33
                    ?intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE,BluetoothDevice.class)
                    :intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE);
                String name=intent.getStringExtra(BluetoothDevice.EXTRA_NAME);
                if(device!=null&&device.getType()!=BluetoothDevice.DEVICE_TYPE_LE){
                    addDevice(device,name);
                    if(matchesInvite(device,name))joinDevice(device);
                }
            }else if(BluetoothAdapter.ACTION_DISCOVERY_FINISHED.equals(intent.getAction())){
                scanning=false;
                setSearchStatus(devices.isEmpty()?"未找到房主设备":"选择房主设备");
            }
        }
    };

    private void search(){
        devices.clear();names.clear();list.clearChoices();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(false);
        for(BluetoothDevice device:bluetooth.getBondedDevices()){
            if(device.getType()!=BluetoothDevice.DEVICE_TYPE_LE){
                addDevice(device,null);
                if(matchesInvite(device,device.getName())){joinDevice(device);return;}
            }
        }
        if(expectedName!=null)status.setText("正在寻找房主 "+expectedName+"…");
        if(!canScan){
            setSearchStatus(devices.isEmpty()?"需要搜索权限才能发现附近设备":"选择已配对的房主设备");
            return;
        }
        if(!registered){
            IntentFilter filter=new IntentFilter(BluetoothDevice.ACTION_FOUND);
            filter.addAction(BluetoothAdapter.ACTION_DISCOVERY_FINISHED);
            if(Build.VERSION.SDK_INT>=33)activity.registerReceiver(discovery,filter,Context.RECEIVER_EXPORTED);
            else activity.registerReceiver(discovery,filter);
            registered=true;
        }
        scanning=bluetooth.isDiscovering()||bluetooth.startDiscovery();
        setSearchStatus(scanning?"正在搜索附近设备…":devices.isEmpty()?"无法搜索附近设备":"选择已配对的房主设备");
    }

    private void setSearchStatus(String message){
        status.setText(message);
        if(canScan)dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setEnabled(!scanning);
    }

    private void addDevice(BluetoothDevice device,String name){
        if(devices.contains(device))return;
        devices.add(device);
        String address=device.getAddress();
        if(name==null||name.isEmpty())name=device.getName();
        names.add(name==null||name.isEmpty()?address:name+" · "+address.substring(12));
    }

    private void join(){
        int position=list.getCheckedItemPosition();
        if(position<0||position>=devices.size())return;
        String pin=code.getText().toString();
        if(!pin.matches("[1-9][0-9]{5}")){code.setError("请输入 6 位房间码");return;}
        joinDevice(devices.get(position));
    }

    private boolean matchesInvite(BluetoothDevice device,String name){
        return expectedName!=null&&name!=null&&expectedName.equals(name);
    }

    private void joinDevice(BluetoothDevice device){
        int pin=inviteCode==0?parseCode():inviteCode;
        if(pin==0)return;
        String address=device.getAddress();
        dismiss();
        onJoin.accept(address,pin);
    }

    private int parseCode(){
        String pin=code.getText().toString();
        if(!pin.matches("[1-9][0-9]{5}")){code.setError("请输入 6 位房间码");return 0;}
        return Integer.parseInt(pin);
    }

    private void stopSearch(){
        if(registered){
            activity.unregisterReceiver(discovery);
            registered=false;
        }
        if(!scanning)return;
        scanning=false;
        try{bluetooth.cancelDiscovery();}catch(SecurityException ignored){}
    }
}
