package com.hamseda;

import android.app.Activity;
import android.os.Bundle;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

public class TorchActivity extends Activity {
    private Engine engine;
    private TorchController torchController;

    private LinearLayout btnPower;
    private TextView tvTorchState, btnSteady, btnRhythm, btnStrobe;
    private TextView tvSensitivity, tvStrobeSpeed;
    private VisualizerView torchVisualizer;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_torch);

        engine = Engine.getInstance(this);
        torchController = engine.getTorchController();

        if (!torchController.hasFlash()) {
            Toast.makeText(this, "این دستگاه فاقد چراغ فلش است", Toast.LENGTH_LONG).show();
        }

        bindViews();
        updateTorchUI(torchController.isHardwareOn(), torchController.getMode());
    }

    private void bindViews() {
        btnPower = findViewById(R.id.btn_torch_power);
        tvTorchState = findViewById(R.id.tv_torch_state);
        btnSteady = findViewById(R.id.btn_mode_steady);
        btnRhythm = findViewById(R.id.btn_mode_rhythm);
        btnStrobe = findViewById(R.id.btn_mode_strobe);
        tvSensitivity = findViewById(R.id.tv_sensitivity);
        tvStrobeSpeed = findViewById(R.id.tv_strobe_speed);
        torchVisualizer = findViewById(R.id.torch_visualizer);

        Switch switchSync = findViewById(R.id.switch_group_sync);
        SeekBar seekSens = findViewById(R.id.seek_sensitivity);
        SeekBar seekStrobe = findViewById(R.id.seek_strobe_speed);

        switchSync.setChecked(torchController.isGroupSyncEnabled());
        switchSync.setOnCheckedChangeListener((buttonView, isChecked) -> {
            torchController.setGroupSyncEnabled(isChecked);
            engine.sendPresenceBeacon();
        });

        btnPower.setOnClickListener(v -> {
            if (torchController.getMode() == TorchController.TORCH_OFF) {
                torchController.setMode(TorchController.TORCH_STEADY);
            } else {
                torchController.setMode(TorchController.TORCH_OFF);
            }
        });

        btnSteady.setOnClickListener(v -> torchController.setMode(TorchController.TORCH_STEADY));
        btnRhythm.setOnClickListener(v -> torchController.setMode(TorchController.TORCH_RHYTHM));
        btnStrobe.setOnClickListener(v -> torchController.setMode(TorchController.TORCH_STROBE));

        findViewById(R.id.btn_group_flash_on).setOnClickListener(v -> engine.sendGroupTorchCommand(true));
        findViewById(R.id.btn_group_flash_off).setOnClickListener(v -> engine.sendGroupTorchCommand(false));

        seekSens.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                int pct = progress + 10; // 10..100
                engine.getBeatDetector().setSensitivity(pct / 100f);
                tvSensitivity.setText("حساسیت تشخیص ریتم: " + pct + "٪");
            }
            @Override public void onStartTrackingTouch(SeekBar seekBar) {}
            @Override public void onStopTrackingTouch(SeekBar seekBar) {}
        });

        seekStrobe.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                int ms = progress + 80; // 80..800ms
                torchController.setStrobeIntervalMs(ms);
                tvStrobeSpeed.setText("سرعت چشمک‌زن: " + ms + " میلی‌ثانیه");
            }
            @Override public void onStartTrackingTouch(SeekBar seekBar) {}
            @Override public void onStopTrackingTouch(SeekBar seekBar) {}
        });

        findViewById(R.id.nav_audio_from_torch).setOnClickListener(v -> {
            finish();
            overridePendingTransition(0, 0);
        });

        torchController.setListener(this::updateTorchUI);
        engine.setUiListener((level, isBeat) -> torchVisualizer.updateAudio(level, isBeat));
    }

    private void updateTorchUI(boolean isOn, int mode) {
        btnPower.setBackgroundResource(isOn ? R.drawable.bg_card_active : R.drawable.bg_card_glass);
        tvTorchState.setText(isOn ? "روشن" : "خاموش");

        btnSteady.setBackgroundResource(mode == TorchController.TORCH_STEADY ? R.drawable.bg_card_active : R.drawable.bg_card_glass);
        btnRhythm.setBackgroundResource(mode == TorchController.TORCH_RHYTHM ? R.drawable.bg_card_active : R.drawable.bg_card_glass);
        btnStrobe.setBackgroundResource(mode == TorchController.TORCH_STROBE ? R.drawable.bg_card_active : R.drawable.bg_card_glass);
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        torchController.setListener(null);
    }
}
