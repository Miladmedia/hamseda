package com.hamseda;

import android.content.Context;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraManager;
import android.os.Handler;
import android.os.Looper;

/**
 * کنترلر اختصاصی چراغ قوه گوشی با پشتیبانی از حالت ثابت، ریتم آهنگ و چشمک‌زن
 */
public class TorchController {
    public static final int TORCH_OFF = 0;
    public static final int TORCH_STEADY = 1;
    public static final int TORCH_RHYTHM = 2;
    public static final int TORCH_STROBE = 3;

    private static TorchController instance;

    private final CameraManager cameraManager;
    private String cameraId;
    private final Handler handler = new Handler(Looper.getMainLooper());

    private int mode = TORCH_OFF;
    private boolean groupSyncEnabled = true;
    private boolean hardwareOn = false;
    private int strobeIntervalMs = 220;
    private Thread strobeThread;
    private volatile boolean strobeRunning = false;

    public interface Listener {
        void onTorchStateChanged(boolean isOn, int mode);
    }

    private Listener listener;

    private TorchController(Context context) {
        cameraManager = (CameraManager) context.getApplicationContext().getSystemService(Context.CAMERA_SERVICE);
        findFlashCamera();
    }

    public static synchronized TorchController getInstance(Context context) {
        if (instance == null) {
            instance = new TorchController(context);
        }
        return instance;
    }

    private void findFlashCamera() {
        if (cameraManager == null) return;
        try {
            for (String id : cameraManager.getCameraIdList()) {
                CameraCharacteristics chars = cameraManager.getCameraCharacteristics(id);
                Boolean hasFlash = chars.get(CameraCharacteristics.FLASH_INFO_AVAILABLE);
                Integer facing = chars.get(CameraCharacteristics.LENS_FACING);
                if (Boolean.TRUE.equals(hasFlash) && facing != null && facing == CameraCharacteristics.LENS_FACING_BACK) {
                    cameraId = id;
                    return;
                }
            }
            for (String id : cameraManager.getCameraIdList()) {
                Boolean hasFlash = cameraManager.getCameraCharacteristics(id).get(CameraCharacteristics.FLASH_INFO_AVAILABLE);
                if (Boolean.TRUE.equals(hasFlash)) {
                    cameraId = id;
                    return;
                }
            }
        } catch (Exception ignored) {
        }
    }

    public boolean hasFlash() {
        return cameraId != null;
    }

    public void setListener(Listener listener) {
        this.listener = listener;
    }

    public int getMode() {
        return mode;
    }

    public boolean isHardwareOn() {
        return hardwareOn;
    }

    public boolean isGroupSyncEnabled() {
        return groupSyncEnabled;
    }

    public void setGroupSyncEnabled(boolean enabled) {
        this.groupSyncEnabled = enabled;
    }

    public void setStrobeIntervalMs(int ms) {
        this.strobeIntervalMs = Math.max(80, Math.min(800, ms));
    }

    public int getStrobeIntervalMs() {
        return strobeIntervalMs;
    }

    public synchronized void setMode(int newMode) {
        stopStrobe();
        this.mode = newMode;
        if (newMode == TORCH_OFF) {
            setHardwareTorch(false);
        } else if (newMode == TORCH_STEADY) {
            setHardwareTorch(true);
        } else if (newMode == TORCH_RHYTHM) {
            setHardwareTorch(false);
        } else if (newMode == TORCH_STROBE) {
            startStrobe();
        }
        notifyListener();
    }

    /**
     * روشن کردن لحظه‌ای چراغ هنگام تشخیص ضرب‌آهنگ (Beat)
     */
    public void triggerBeatPulse() {
        if (mode != TORCH_RHYTHM && !groupSyncEnabled) return;
        if (mode == TORCH_STEADY || mode == TORCH_STROBE) return;
        if (mode == TORCH_OFF && !groupSyncEnabled) return;

        setHardwareTorch(true);
        handler.removeCallbacks(turnOffRunnable);
        handler.postDelayed(turnOffRunnable, 65);
    }

    /**
     * اعمال دستور گروهی از شبکه
     */
    public void applyRemoteCommand(boolean on) {
        if (!groupSyncEnabled) return;
        if (on) {
            setHardwareTorch(true);
            handler.removeCallbacks(turnOffRunnable);
            handler.postDelayed(turnOffRunnable, 75);
        } else {
            setHardwareTorch(false);
        }
    }

    private final Runnable turnOffRunnable = () -> setHardwareTorch(false);

    private void startStrobe() {
        strobeRunning = true;
        strobeThread = new Thread(() -> {
            boolean state = true;
            while (strobeRunning && mode == TORCH_STROBE) {
                setHardwareTorch(state);
                state = !state;
                try {
                    Thread.sleep(strobeIntervalMs);
                } catch (InterruptedException e) {
                    break;
                }
            }
            setHardwareTorch(false);
        });
        strobeThread.start();
    }

    private void stopStrobe() {
        strobeRunning = false;
        if (strobeThread != null) {
            strobeThread.interrupt();
            strobeThread = null;
        }
    }

    private void setHardwareTorch(boolean on) {
        if (cameraManager == null || cameraId == null) return;
        if (hardwareOn == on) return;
        try {
            cameraManager.setTorchMode(cameraId, on);
            hardwareOn = on;
            notifyListener();
        } catch (Exception ignored) {
        }
    }

    private void notifyListener() {
        if (listener != null) {
            handler.post(() -> {
                if (listener != null) listener.onTorchStateChanged(hardwareOn, mode);
            });
        }
    }

    public void release() {
        stopStrobe();
        setHardwareTorch(false);
    }
}
