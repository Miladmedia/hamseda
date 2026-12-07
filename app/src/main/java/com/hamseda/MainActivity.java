package com.hamseda;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.media.projection.MediaProjectionManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.util.List;

public class MainActivity extends Activity {
    private static final String PREFS_NAME = "HamSedaPrefs";
    private static final String KEY_LOCAL_NAME = "local_name";
    private static final int REQ_PERMISSIONS = 101;
    private static final int REQ_MEDIA_PROJECTION = 102;

    private LinearLayout cardHome, cardMic, cardSpeaker, cardShare, peersContainer;
    private TextView tvActiveRole, tvLatency, tvPeerCount, tvBitrate, btnDeviceName, tvNoPeers;
    private VisualizerView visualizer;

    private Engine engine;
    private final Handler uiHandler = new Handler(Looper.getMainLooper());
    private boolean updating = true;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        engine = Engine.getInstance(this);
        String deviceName = loadDeviceName();
        engine.setLocalName(deviceName);

        bindViews();
        requestNeededPermissions();
        startAudioService();
        engine.start();

        engine.setUiListener((level, isBeat) -> visualizer.updateAudio(level, isBeat));

        startUiRefreshLoop();
        updateUI();
    }

    private void bindViews() {
        cardHome = findViewById(R.id.card_home);
        cardMic = findViewById(R.id.card_mic);
        cardSpeaker = findViewById(R.id.card_speaker);
        cardShare = findViewById(R.id.card_share);
        peersContainer = findViewById(R.id.peers_container);

        tvActiveRole = findViewById(R.id.tv_active_role);
        tvLatency = findViewById(R.id.tv_latency);
        tvPeerCount = findViewById(R.id.tv_peer_count);
        tvBitrate = findViewById(R.id.tv_bitrate);
        btnDeviceName = findViewById(R.id.btn_device_name);
        tvNoPeers = findViewById(R.id.tv_no_peers);
        visualizer = findViewById(R.id.visualizer);

        btnDeviceName.setText(engine.getLocalName());
        btnDeviceName.setOnClickListener(v -> showChangeNameDialog());

        cardHome.setOnClickListener(v -> selectRole(Engine.MODE_HOME));
        cardMic.setOnClickListener(v -> {
            if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, REQ_PERMISSIONS);
                return;
            }
            selectRole(Engine.MODE_MIC);
        });
        cardSpeaker.setOnClickListener(v -> requestSystemAudioCapture());
        cardShare.setOnClickListener(v -> selectRole(Engine.MODE_SHARE));

        findViewById(R.id.btn_add_ip).setOnClickListener(v -> showAddIpDialog());
        findViewById(R.id.card_about).setOnClickListener(v -> {
            Intent browserIntent = new Intent(Intent.ACTION_VIEW, Uri.parse("https://milad-media.ir"));
            startActivity(browserIntent);
        });
        findViewById(R.id.nav_torch).setOnClickListener(v -> {
            Intent intent = new Intent(this, TorchActivity.class);
            startActivity(intent);
            overridePendingTransition(0, 0);
        });
    }

    private void selectRole(int role) {
        engine.setMode(role);
        updateUI();
    }

    private void requestSystemAudioCapture() {
        MediaProjectionManager mpm = (MediaProjectionManager) getSystemService(MEDIA_PROJECTION_SERVICE);
        if (mpm != null) {
            startActivityForResult(mpm.createScreenCaptureIntent(), REQ_MEDIA_PROJECTION);
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_MEDIA_PROJECTION && resultCode == RESULT_OK && data != null) {
            Intent svc = new Intent(this, AudioService.class);
            svc.setAction(AudioService.ACTION_START_PROJECTION);
            svc.putExtra(AudioService.EXTRA_RESULT_CODE, resultCode);
            svc.putExtra(AudioService.EXTRA_RESULT_DATA, data);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                startForegroundService(svc);
            } else {
                startService(svc);
            }
            selectRole(Engine.MODE_SPEAKER);
        } else if (requestCode == REQ_MEDIA_PROJECTION) {
            Toast.makeText(this, "مجوز ضبط صدای سیستم صادر نشد", Toast.LENGTH_SHORT).show();
        }
    }

    private void requestNeededPermissions() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
                || checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                requestPermissions(new String[]{
                    Manifest.permission.RECORD_AUDIO,
                    Manifest.permission.POST_NOTIFICATIONS
                }, REQ_PERMISSIONS);
            }
        } else {
            if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, REQ_PERMISSIONS);
            }
        }
    }

    private void startAudioService() {
        Intent serviceIntent = new Intent(this, AudioService.class);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            startForegroundService(serviceIntent);
        } else {
            startService(serviceIntent);
        }
    }

    private String loadDeviceName() {
        SharedPreferences prefs = getSharedPreferences(PREFS_NAME, MODE_PRIVATE);
        String name = prefs.getString(KEY_LOCAL_NAME, null);
        if (name == null) {
            name = "گوشی-" + String.format("%04d", (int) (Math.random() * 10000));
            prefs.edit().putString(KEY_LOCAL_NAME, name).apply();
        }
        return name;
    }

    private void showChangeNameDialog() {
        AlertDialog.Builder builder = new AlertDialog.Builder(this);
        builder.setTitle("نام دستگاه در شبکه");
        EditText input = new EditText(this);
        input.setText(engine.getLocalName());
        builder.setView(input);
        builder.setPositiveButton("ذخیره", (d, w) -> {
            String newName = input.getText().toString().trim();
            if (!newName.isEmpty()) {
                getSharedPreferences(PREFS_NAME, MODE_PRIVATE)
                    .edit().putString(KEY_LOCAL_NAME, newName).apply();
                engine.setLocalName(newName);
                btnDeviceName.setText(newName);
            }
        });
        builder.setNegativeButton("لغو", null);
        builder.show();
    }

    private void showAddIpDialog() {
        AlertDialog.Builder builder = new AlertDialog.Builder(this);
        builder.setTitle("اتصال دستی با آدرس IP");
        EditText input = new EditText(this);
        input.setHint("مثلاً 192.168.1.105");
        builder.setView(input);
        builder.setPositiveButton("اتصال", (d, w) -> {
            String ip = input.getText().toString().trim();
            if (!ip.isEmpty()) {
                engine.addManualPeer(ip);
                updateUI();
            }
        });
        builder.setNegativeButton("لغو", null);
        builder.show();
    }

    private void startUiRefreshLoop() {
        uiHandler.postDelayed(new Runnable() {
            @Override
            public void run() {
                if (!updating) return;
                updateUI();
                uiHandler.postDelayed(this, 600);
            }
        }, 600);
    }

    private void updateUI() {
        int mode = engine.getMode();
        cardHome.setBackgroundResource(mode == Engine.MODE_HOME ? R.drawable.bg_card_active : R.drawable.bg_card_glass);
        cardMic.setBackgroundResource(mode == Engine.MODE_MIC ? R.drawable.bg_card_active : R.drawable.bg_card_glass);
        cardSpeaker.setBackgroundResource(mode == Engine.MODE_SPEAKER ? R.drawable.bg_card_active : R.drawable.bg_card_glass);
        cardShare.setBackgroundResource(mode == Engine.MODE_SHARE ? R.drawable.bg_card_active : R.drawable.bg_card_glass);

        String roleText = "شنونده";
        if (mode == Engine.MODE_MIC) roleText = "میکروفون (پخش زنده)";
        else if (mode == Engine.MODE_SPEAKER) roleText = "صدای سیستم";
        else if (mode == Engine.MODE_SHARE) roleText = "همرسان (رله شبکه)";
        tvActiveRole.setText("حالت فعلی: " + roleText);

        int latency = engine.getAvgLatencyMs();
        tvLatency.setText(latency > 0 ? ("تأخیر: " + latency + " ms") : "تأخیر: -- ms");
        tvPeerCount.setText("دستگاه‌های متصل: " + engine.getPeerCount());
        tvBitrate.setText(engine.getKbps() + " kbps • UDP");

        renderPeers(engine.getPeers());
    }

    private void renderPeers(List<PeerInfo> list) {
        peersContainer.removeAllViews();
        if (list.isEmpty()) {
            peersContainer.addView(tvNoPeers);
            tvNoPeers.setVisibility(View.VISIBLE);
            return;
        }

        for (PeerInfo p : list) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(8, 14, 8, 14);

            LinearLayout left = new LinearLayout(this);
            left.setOrientation(LinearLayout.VERTICAL);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
            left.setLayoutParams(lp);

            TextView tvName = new TextView(this);
            tvName.setText(p.name);
            tvName.setTextColor(0xFFF8FAFC);
            tvName.setTextSize(14f);

            TextView tvIp = new TextView(this);
            tvIp.setText(p.ip + (p.rttMs > 0 ? (" • " + p.rttMs + " ms") : ""));
            tvIp.setTextColor(0xFF94A3B8);
            tvIp.setTextSize(11f);

            left.addView(tvName);
            left.addView(tvIp);

            TextView tvRole = new TextView(this);
            tvRole.setText(p.getRoleLabel());
            tvRole.setTextColor(0xFF00E5FF);
            tvRole.setTextSize(12f);
            tvRole.setPadding(16, 6, 16, 6);
            tvRole.setBackgroundResource(R.drawable.bg_card_glass);

            row.addView(left);
            row.addView(tvRole);
            peersContainer.addView(row);
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (engine != null) {
            engine.setUiListener((level, isBeat) -> visualizer.updateAudio(level, isBeat));
        }
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        updating = false;
        uiHandler.removeCallbacksAndMessages(null);
    }
}
