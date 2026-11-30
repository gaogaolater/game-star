package io.game4.pocket;

import android.app.Activity;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothManager;
import android.content.Intent;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.io.File;
import java.io.IOException;
import org.json.JSONException;
import org.json.JSONObject;

public final class GameSync extends Activity {
    private Skin skin;
    private JSONObject game;
    private RoomCode invite;
    private LinkRoom room;
    private String device;
    private TextView status;
    private ImageView qr;
    private Button retry, close;

    @Override protected void onCreate(Bundle state) {
        skin = Skin.fromIntent(getIntent());
        skin.applyTheme(this);
        super.onCreate(state);
        skin.applySystemBars(getWindow());
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        createView();
        try {
            String payload = getIntent().getStringExtra("invite");
            if (payload == null) game = new JSONObject(getIntent().getStringExtra("game"));
            else invite = RoomCode.parse(payload);
            device = getIntent().getStringExtra("roomDevice");
            startTransfer();
        } catch (JSONException | RuntimeException e) {
            showFailure("游戏或二维码无效", false);
        }
    }

    private void createView() {
        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setGravity(Gravity.CENTER);
        content.setPadding(dp(24), dp(16), dp(24), dp(16));
        content.setBackgroundColor(skin.background);
        setContentView(content);

        TextView title = new TextView(this);
        title.setText("同步游戏");
        title.setTextColor(skin.text);
        title.setTextSize(22);
        title.setGravity(Gravity.CENTER);
        content.addView(title, -1, -2);

        qr = new ImageView(this);
        qr.setContentDescription("游戏同步二维码");
        qr.setVisibility(View.GONE);
        int size = Math.min(dp(256), getResources().getDisplayMetrics().widthPixels - dp(48));
        LinearLayout.LayoutParams qrParams = new LinearLayout.LayoutParams(size, size);
        qrParams.topMargin = dp(16);
        content.addView(qr, qrParams);

        status = new TextView(this);
        status.setTextColor(skin.text);
        status.setTextSize(16);
        status.setGravity(Gravity.CENTER);
        status.setPadding(0, dp(16), 0, dp(16));
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        content.addView(status, -1, -2);

        retry = new Button(this);
        retry.setText("重试");
        retry.setVisibility(View.GONE);
        retry.setOnClickListener(v -> startTransfer());
        content.addView(retry, -2, -2);

        close = new Button(this);
        close.setText("取消");
        close.setOnClickListener(v -> finish());
        content.addView(close, -2, -2);
    }

    private int dp(int value) { return Math.round(value * getResources().getDisplayMetrics().density); }

    private void startTransfer() {
        boolean host = invite == null;
        boolean bluetooth = host ? getIntent().getBooleanExtra("bluetooth", false) : invite.bluetooth;
        BluetoothAdapter adapter = null;
        if (bluetooth) {
            BluetoothManager manager = getSystemService(BluetoothManager.class);
            adapter = manager == null ? null : manager.getAdapter();
            if (adapter == null) { showFailure("此设备不支持蓝牙", false); return; }
        }
        retry.setVisibility(View.GONE);
        qr.setVisibility(View.GONE);
        close.setText("取消");
        status.setText(host ? "正在准备 " + game.optString("title") + "…" : "正在连接对方…");
        LinkRoom connection = new LinkRoom(host, host || bluetooth ? null : LinkRoom.ipv4(invite.target),
                adapter, device, host ? 0 : invite.code, host ? null : invite.key);
        room = connection;
        connection.run(() -> {
            try {
                if (host) {
                    File file = Library.prepare(this, game);
                    GameTransfer.Offer offer = GameTransfer.Offer.from(game, file, LinkRoom.fingerprint(file));
                    connection.share(this, offer, file,
                            (target, details) -> showInvite(connection, target, offer.title),
                            message -> showStatus(connection, message));
                    complete(connection, game);
                } else {
                    JSONObject received = connection.fetch(this, !invite.sync, message -> showStatus(connection, message));
                    complete(connection, received);
                }
            } catch (IOException e) {
                fail(connection, LinkRoom.connectionError(e, false));
            } catch (SecurityException e) {
                fail(connection, "蓝牙连接需要「附近设备」权限");
            } catch (JSONException | RuntimeException e) {
                fail(connection, "无法读取游戏或连接信息");
            } finally {
                connection.close();
            }
        });
    }

    private boolean active(LinkRoom connection) { return room == connection && !isFinishing() && !isDestroyed(); }

    private void showInvite(LinkRoom connection, String target, String title) {
        runOnUiThread(() -> {
            if (!active(connection)) return;
            try {
                String payload = RoomCode.invitation(connection, target, true);
                qr.setImageBitmap(RoomCode.qr(payload, qr.getLayoutParams().width));
                qr.setVisibility(View.VISIBLE);
                status.setText(title + "\n等待对方扫码…");
            } catch (JSONException | IllegalArgumentException e) {
                connection.close();
                showFailure("无法生成同步二维码", true);
            }
        });
    }

    private void showStatus(LinkRoom connection, String message) {
        runOnUiThread(() -> {
            if (active(connection) && !message.contentEquals(status.getText())) status.setText(message);
        });
    }

    private void complete(LinkRoom connection, JSONObject received) {
        runOnUiThread(() -> {
            if (!active(connection)) return;
            if (invite != null && !invite.sync) {
                getSharedPreferences("library", 0).edit()
                        .putLong("recent" + received.optString("id"), System.currentTimeMillis()).apply();
                Intent play = new Intent(this, Player.class).putExtra("game", received.toString())
                        .putExtra("room", LinkRoom.JOIN).putExtra("roomCode", invite.code).putExtra("roomKey", invite.key);
                if (invite.bluetooth) play.putExtra("bluetooth", true).putExtra("roomDevice", device);
                else play.putExtra("roomAddress", invite.target);
                startActivity(skin.applyTo(play));
                finish();
            } else {
                qr.setVisibility(View.GONE);
                status.setText("同步完成\n" + received.optString("title"));
                close.setText("完成");
            }
        });
    }

    private void fail(LinkRoom connection, String message) {
        runOnUiThread(() -> { if (active(connection)) showFailure(message, true); });
    }

    private void showFailure(String message, boolean canRetry) {
        status.setText(message == null ? "连接失败" : message);
        qr.setVisibility(View.GONE);
        retry.setVisibility(canRetry ? View.VISIBLE : View.GONE);
        close.setText("返回");
    }

    @Override protected void onDestroy() {
        if (room != null) room.close();
        super.onDestroy();
    }
}
