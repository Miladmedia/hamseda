package com.hamseda;

import android.content.Context;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioPlaybackCaptureConfiguration;
import android.media.AudioRecord;
import android.media.AudioTrack;
import android.media.MediaRecorder;
import android.media.projection.MediaProjection;
import android.net.nsd.NsdManager;
import android.net.nsd.NsdServiceInfo;
import android.net.wifi.WifiManager;
import android.os.Build;

import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InterfaceAddress;
import java.net.MulticastSocket;
import java.net.NetworkInterface;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * هسته مرکزی شبکه کم‌تأخیر UDP + کشف خودکار وای‌فای + پخش صوت و همگام‌سازی ریتم نور
 */
public class Engine {
    public static final int MODE_HOME = 0;    // شنونده
    public static final int MODE_MIC = 1;     // میکروفون
    public static final int MODE_SPEAKER = 2; // صدای سیستم (API 29+)
    public static final int MODE_SHARE = 3;   // همرسان / رله

    public static final int DISCOVERY_PORT = 49554;
    public static final int AUDIO_PORT = 49555;
    private static final String MULTICAST_GROUP = "239.255.49.55";
    private static final String NSD_SERVICE_TYPE = "_hamseda._udp.";

    // 10ms @ 44.1kHz mono 16-bit = 882 bytes (تک‌بسته UDP بدون تکه‌تکه‌شدن MTU)
    private static final int SAMPLE_RATE = 44100;
    private static final int FRAME_SIZE = 882;

    // انواع بسته UDP صوت/کنترل
    private static final byte PKT_AUDIO = 1;
    private static final byte PKT_TORCH_BEAT = 2;
    private static final byte PKT_TORCH_CMD = 3;
    private static final byte PKT_PING = 4;
    private static final byte PKT_PONG = 5;

    private static Engine instance;

    private final Context context;
    private final String deviceId;
    private String localName;
    private volatile int currentMode = MODE_HOME;
    private volatile boolean running = false;

    private final Map<String, PeerInfo> peers = new ConcurrentHashMap<>();
    private final BeatDetector beatDetector = new BeatDetector();
    private final TorchController torchController;

    private DatagramSocket audioSocket;
    private MulticastSocket discoverySocket;
    private WifiManager.MulticastLock multicastLock;
    private NsdManager nsdManager;
    private NsdManager.RegistrationListener nsdRegListener;
    private NsdManager.DiscoveryListener nsdDiscListener;

    private AudioRecord audioRecord;
    private AudioTrack audioTrack;
    private MediaProjection mediaProjection;

    private int txSeq = 0;
    private int lastRxSeq = -1;
    private volatile float lastAudioLevel = 0f;
    private volatile boolean lastBeat = false;
    private volatile int avgLatencyMs = 0;
    private volatile long bytesPerSec = 0;
    private long byteCounter = 0;
    private long lastStatTime = System.currentTimeMillis();

    public interface AudioUiListener {
        void onAudioFrame(float level, boolean isBeat);
    }

    private AudioUiListener uiListener;

    private Engine(Context context) {
        this.context = context.getApplicationContext();
        this.deviceId = UUID.randomUUID().toString().substring(0, 8);
        this.localName = "دستگاه-" + deviceId.substring(0, 4);
        this.torchController = TorchController.getInstance(this.context);
    }

    public static synchronized Engine getInstance(Context context) {
        if (instance == null) {
            instance = new Engine(context);
        }
        return instance;
    }

    public void setUiListener(AudioUiListener listener) {
        this.uiListener = listener;
    }

    public BeatDetector getBeatDetector() {
        return beatDetector;
    }

    public TorchController getTorchController() {
        return torchController;
    }

    public synchronized void start() {
        if (running) return;
        running = true;

        acquireMulticastLock();
        initAudioTrack();
        startAudioSocket();
        startDiscovery();
        startNsd();
        startCaptureLoop();
        startMaintenanceLoop();
    }

    private void acquireMulticastLock() {
        try {
            WifiManager wm = (WifiManager) context.getSystemService(Context.WIFI_SERVICE);
            if (wm != null) {
                multicastLock = wm.createMulticastLock("hamseda:multicast");
                multicastLock.setReferenceCounted(false);
                multicastLock.acquire();
            }
        } catch (Exception ignored) {
        }
    }

    private void initAudioTrack() {
        try {
            int minBuf = AudioTrack.getMinBufferSize(
                SAMPLE_RATE, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT);
            int bufSize = Math.max(minBuf, FRAME_SIZE * 4);

            AudioAttributes attrs = new AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                .build();

            AudioFormat format = new AudioFormat.Builder()
                .setSampleRate(SAMPLE_RATE)
                .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .build();

            AudioTrack.Builder builder = new AudioTrack.Builder()
                .setAudioAttributes(attrs)
                .setAudioFormat(format)
                .setBufferSizeInBytes(bufSize)
                .setTransferMode(AudioTrack.MODE_STREAM);

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                builder.setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY);
            }
            audioTrack = builder.build();
            audioTrack.play();
        } catch (Exception e) {
            e.printStackTrace();
        }
    }

    private synchronized void restartAudioRecord() {
        stopAudioRecord();
        if (currentMode != MODE_MIC && currentMode != MODE_SPEAKER) return;

        try {
            int minBuf = AudioRecord.getMinBufferSize(
                SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
            int bufSize = Math.max(minBuf, FRAME_SIZE * 4);

            AudioFormat format = new AudioFormat.Builder()
                .setSampleRate(SAMPLE_RATE)
                .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .build();

            AudioRecord.Builder builder = new AudioRecord.Builder()
                .setAudioFormat(format)
                .setBufferSizeInBytes(bufSize);

            if (currentMode == MODE_SPEAKER && mediaProjection != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                AudioPlaybackCaptureConfiguration config = new AudioPlaybackCaptureConfiguration.Builder(mediaProjection)
                    .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
                    .addMatchingUsage(AudioAttributes.USAGE_GAME)
                    .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
                    .build();
                builder.setAudioPlaybackCaptureConfig(config);
            } else {
                builder.setAudioSource(MediaRecorder.AudioSource.MIC);
            }

            audioRecord = builder.build();
            audioRecord.startRecording();
        } catch (Exception e) {
            e.printStackTrace();
        }
    }

    private void stopAudioRecord() {
        try {
            if (audioRecord != null) {
                if (audioRecord.getRecordingState() == AudioRecord.RECORDSTATE_RECORDING) {
                    audioRecord.stop();
                }
                audioRecord.release();
                audioRecord = null;
            }
        } catch (Exception ignored) {
        }
    }

    private void startAudioSocket() {
        try {
            audioSocket = new DatagramSocket(AUDIO_PORT);
            audioSocket.setReuseAddress(true);
            audioSocket.setTrafficClass(0x10); // IPTOS_LOWDELAY
            audioSocket.setReceiveBufferSize(65536);
            audioSocket.setSendBufferSize(65536);
        } catch (Exception e) {
            e.printStackTrace();
            return;
        }

        new Thread(() -> {
            byte[] buf = new byte[FRAME_SIZE + 64];
            DatagramPacket packet = new DatagramPacket(buf, buf.length);
            while (running && audioSocket != null && !audioSocket.isClosed()) {
                try {
                    audioSocket.receive(packet);
                    int len = packet.getLength();
                    if (len < 9) continue;

                    byte type = buf[0];
                    int seq = ByteBuffer.wrap(buf, 1, 4).getInt();
                    int ts = ByteBuffer.wrap(buf, 5, 4).getInt();
                    String senderIp = packet.getAddress().getHostAddress();

                    if (type == PKT_AUDIO) {
                        if (currentMode == MODE_HOME || currentMode == MODE_SHARE) {
                            // جلوگیری از پخش بسته‌های قدیمی و خارج از ترتیب
                            if (seq > lastRxSeq || (lastRxSeq - seq) > 100) {
                                lastRxSeq = seq;
                                int audioLen = len - 9;
                                if (audioTrack != null && audioLen > 0) {
                                    audioTrack.write(buf, 9, audioLen, AudioTrack.WRITE_NON_BLOCKING);
                                    byteCounter += audioLen;
                                }
                                // تحلیل ریتم و نمایشگر موج برای شنونده
                                byte[] pcmCopy = new byte[audioLen];
                                System.arraycopy(buf, 9, pcmCopy, 0, audioLen);
                                BeatDetector.Result res = beatDetector.process(pcmCopy, audioLen);
                                lastAudioLevel = res.normalizedLevel;
                                lastBeat = res.isBeat;
                                if (uiListener != null) {
                                    uiListener.onAudioFrame(res.normalizedLevel, res.isBeat);
                                }
                                if (res.isBeat && torchController.getMode() == TorchController.TORCH_RHYTHM) {
                                    torchController.triggerBeatPulse();
                                }

                                // اگر در حالت همرسان (رله) هستیم، به سایر شنوندگان بازپخش کن
                                if (currentMode == MODE_SHARE) {
                                    relayPacketToListeners(buf, len, senderIp);
                                }
                            }
                        }
                    } else if (type == PKT_TORCH_BEAT) {
                        torchController.triggerBeatPulse();
                    } else if (type == PKT_TORCH_CMD) {
                        boolean on = (len > 9 && buf[9] == 1);
                        torchController.applyRemoteCommand(on);
                    } else if (type == PKT_PING) {
                        sendPong(packet.getAddress(), ts);
                    } else if (type == PKT_PONG) {
                        int nowTs = (int) (System.currentTimeMillis() & 0x7FFFFFFF);
                        int rtt = Math.max(1, nowTs - ts);
                        updatePeerRtt(senderIp, rtt);
                    }
                } catch (Exception ignored) {
                }
            }
        }, "HamSeda-AudioRx").start();
    }

    private void startCaptureLoop() {
        new Thread(() -> {
            byte[] pcm = new byte[FRAME_SIZE];
            while (running) {
                try {
                    if ((currentMode == MODE_MIC || currentMode == MODE_SPEAKER) && audioRecord != null) {
                        int read = audioRecord.read(pcm, 0, FRAME_SIZE);
                        if (read > 0) {
                            byteCounter += read;
                            BeatDetector.Result res = beatDetector.process(pcm, read);
                            lastAudioLevel = res.normalizedLevel;
                            lastBeat = res.isBeat;
                            if (uiListener != null) {
                                uiListener.onAudioFrame(res.normalizedLevel, res.isBeat);
                            }

                            sendAudioPacket(pcm, read);

                            if (res.isBeat) {
                                if (torchController.getMode() == TorchController.TORCH_RHYTHM) {
                                    torchController.triggerBeatPulse();
                                }
                                broadcastControlPacket(PKT_TORCH_BEAT, null);
                            }
                        }
                    } else {
                        Thread.sleep(25);
                    }
                } catch (Exception e) {
                    try { Thread.sleep(20); } catch (InterruptedException ignored) {}
                }
            }
        }, "HamSeda-AudioTx").start();
    }

    private void sendAudioPacket(byte[] pcm, int len) {
        if (audioSocket == null || audioSocket.isClosed()) return;
        ByteBuffer bb = ByteBuffer.allocate(9 + len);
        bb.put(PKT_AUDIO);
        bb.putInt(++txSeq);
        bb.putInt((int) (System.currentTimeMillis() & 0x7FFFFFFF));
        bb.put(pcm, 0, len);
        byte[] data = bb.array();

        for (PeerInfo peer : peers.values()) {
            if (peer.role == MODE_HOME || peer.role == MODE_SHARE) {
                sendUdpUnicast(data, data.length, peer.ip);
            }
        }
    }

    private void relayPacketToListeners(byte[] data, int len, String excludeIp) {
        for (PeerInfo peer : peers.values()) {
            if (!peer.ip.equals(excludeIp) && peer.role == MODE_HOME) {
                sendUdpUnicast(data, len, peer.ip);
            }
        }
    }

    public void sendGroupTorchCommand(boolean on) {
        broadcastControlPacket(PKT_TORCH_CMD, new byte[]{(byte) (on ? 1 : 0)});
    }

    private void broadcastControlPacket(byte type, byte[] payload) {
        int pLen = payload != null ? payload.length : 0;
        ByteBuffer bb = ByteBuffer.allocate(9 + pLen);
        bb.put(type);
        bb.putInt(0);
        bb.putInt((int) (System.currentTimeMillis() & 0x7FFFFFFF));
        if (payload != null) bb.put(payload);
        byte[] data = bb.array();
        for (PeerInfo peer : peers.values()) {
            sendUdpUnicast(data, data.length, peer.ip);
        }
    }

    private void sendPong(InetAddress addr, int origTs) {
        ByteBuffer bb = ByteBuffer.allocate(9);
        bb.put(PKT_PONG);
        bb.putInt(0);
        bb.putInt(origTs);
        byte[] data = bb.array();
        try {
            if (audioSocket != null && !audioSocket.isClosed()) {
                audioSocket.send(new DatagramPacket(data, data.length, addr, AUDIO_PORT));
            }
        } catch (Exception ignored) {
        }
    }

    private void sendUdpUnicast(byte[] data, int len, String ip) {
        try {
            if (audioSocket != null && !audioSocket.isClosed()) {
                InetAddress addr = InetAddress.getByName(ip);
                audioSocket.send(new DatagramPacket(data, len, addr, AUDIO_PORT));
            }
        } catch (Exception ignored) {
        }
    }

    private void startDiscovery() {
        try {
            discoverySocket = new MulticastSocket(DISCOVERY_PORT);
            discoverySocket.setReuseAddress(true);
            discoverySocket.setBroadcast(true);
            try {
                discoverySocket.joinGroup(InetAddress.getByName(MULTICAST_GROUP));
            } catch (Exception ignored) {
            }
        } catch (Exception e) {
            e.printStackTrace();
            return;
        }

        // دریافت پیام‌های حضور دستگاه‌های هم‌شبکه
        new Thread(() -> {
            byte[] buf = new byte[512];
            DatagramPacket pkt = new DatagramPacket(buf, buf.length);
            while (running && discoverySocket != null && !discoverySocket.isClosed()) {
                try {
                    discoverySocket.receive(pkt);
                    String msg = new String(buf, 0, pkt.getLength(), StandardCharsets.UTF_8);
                    String senderIp = pkt.getAddress().getHostAddress();
                    parsePresence(msg, senderIp);
                } catch (Exception ignored) {
                }
            }
        }, "HamSeda-DiscRx").start();

        // ارسال پیام حضور روی Broadcast و Multicast
        new Thread(() -> {
            while (running) {
                sendPresenceBeacon();
                try {
                    Thread.sleep(1200);
                } catch (InterruptedException e) {
                    break;
                }
            }
        }, "HamSeda-DiscTx").start();
    }

    public void sendPresenceBeacon() {
        if (!running || discoverySocket == null || discoverySocket.isClosed()) return;
        new Thread(() -> {
            try {
                String payload = "HS1|" + deviceId + "|" + localName.replace("|", " ")
                    + "|" + currentMode + "|" + (torchController.isGroupSyncEnabled() ? 1 : 0);
                byte[] data = payload.getBytes(StandardCharsets.UTF_8);

                // ۱. Broadcast عمومی
                try {
                    discoverySocket.send(new DatagramPacket(
                        data, data.length, InetAddress.getByName("255.255.255.255"), DISCOVERY_PORT));
                } catch (Exception ignored) {}

                // ۲. Multicast گروهی
                try {
                    discoverySocket.send(new DatagramPacket(
                        data, data.length, InetAddress.getByName(MULTICAST_GROUP), DISCOVERY_PORT));
                } catch (Exception ignored) {}

                // ۳. Broadcast دقیق زیرشبکه Wi-Fi / Hotspot
                Enumeration<NetworkInterface> ifaces = NetworkInterface.getNetworkInterfaces();
                while (ifaces != null && ifaces.hasMoreElements()) {
                    NetworkInterface nif = ifaces.nextElement();
                    if (nif.isLoopback() || !nif.isUp()) continue;
                    for (InterfaceAddress ia : nif.getInterfaceAddresses()) {
                        InetAddress bcast = ia.getBroadcast();
                        if (bcast != null) {
                            try {
                                discoverySocket.send(new DatagramPacket(data, data.length, bcast, DISCOVERY_PORT));
                            } catch (Exception ignored) {}
                        }
                    }
                }
            } catch (Exception ignored) {
            }
        }).start();
    }

    private void parsePresence(String msg, String senderIp) {
        if (!msg.startsWith("HS1|")) return;
        String[] parts = msg.split("\\|");
        if (parts.length < 5) return;
        String id = parts[1];
        if (id.equals(deviceId)) return; // نادیده گرفتن خود دستگاه

        String name = parts[2];
        int role = 0;
        boolean tSync = true;
        try {
            role = Integer.parseInt(parts[3]);
            tSync = "1".equals(parts[4]);
        } catch (NumberFormatException ignored) {}

        PeerInfo existing = peers.get(id);
        if (existing == null) {
            peers.put(id, new PeerInfo(id, name, senderIp, role, tSync));
        } else {
            existing.name = name;
            existing.ip = senderIp;
            existing.role = role;
            existing.torchSync = tSync;
            existing.lastSeenMs = System.currentTimeMillis();
        }
    }

    private void startNsd() {
        try {
            nsdManager = (NsdManager) context.getSystemService(Context.NSD_SERVICE);
            if (nsdManager == null) return;

            NsdServiceInfo serviceInfo = new NsdServiceInfo();
            serviceInfo.setServiceName("HamSeda-" + deviceId);
            serviceInfo.setServiceType(NSD_SERVICE_TYPE);
            serviceInfo.setPort(AUDIO_PORT);

            nsdRegListener = new NsdManager.RegistrationListener() {
                @Override public void onRegistrationFailed(NsdServiceInfo s, int err) {}
                @Override public void onUnregistrationFailed(NsdServiceInfo s, int err) {}
                @Override public void onServiceRegistered(NsdServiceInfo s) {}
                @Override public void onServiceUnregistered(NsdServiceInfo s) {}
            };
            nsdManager.registerService(serviceInfo, NsdManager.PROTOCOL_DNS_SD, nsdRegListener);

            nsdDiscListener = new NsdManager.DiscoveryListener() {
                @Override public void onDiscoveryStarted(String regType) {}
                @Override public void onDiscoveryStopped(String serviceType) {}
                @Override public void onStartDiscoveryFailed(String serviceType, int errorCode) {}
                @Override public void onStopDiscoveryFailed(String serviceType, int errorCode) {}
                @Override public void onServiceLost(NsdServiceInfo service) {}

                @Override
                public void onServiceFound(NsdServiceInfo service) {
                    if (service.getServiceName().equals("HamSeda-" + deviceId)) return;
                    try {
                        nsdManager.resolveService(service, new NsdManager.ResolveListener() {
                            @Override public void onResolveFailed(NsdServiceInfo s, int err) {}
                            @Override
                            public void onServiceResolved(NsdServiceInfo resolved) {
                                if (resolved.getHost() != null) {
                                    String ip = resolved.getHost().getHostAddress();
                                    String id = resolved.getServiceName();
                                    if (!peers.containsKey(id)) {
                                        peers.put(id, new PeerInfo(id, resolved.getServiceName(), ip, MODE_HOME, true));
                                    }
                                }
                            }
                        });
                    } catch (Exception ignored) {}
                }
            };
            nsdManager.discoverServices(NSD_SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, nsdDiscListener);
        } catch (Exception ignored) {
        }
    }

    private void startMaintenanceLoop() {
        new Thread(() -> {
            while (running) {
                try {
                    Thread.sleep(1500);
                    long now = System.currentTimeMillis();

                    // حذف دستگاه‌های آفلاین (> 6 ثانیه بدون پیام)
                    for (Map.Entry<String, PeerInfo> entry : peers.entrySet()) {
                        if (now - entry.getValue().lastSeenMs > 6000) {
                            peers.remove(entry.getKey());
                        }
                    }

                    // اندازه‌گیری تأخیر واقعی (Ping)
                    broadcastControlPacket(PKT_PING, null);

                    // محاسبه نرخ انتقال داده
                    long elapsed = Math.max(1, now - lastStatTime);
                    bytesPerSec = (byteCounter * 1000L) / elapsed;
                    byteCounter = 0;
                    lastStatTime = now;

                    // میانگین پینگ
                    int sum = 0, cnt = 0;
                    for (PeerInfo p : peers.values()) {
                        if (p.rttMs > 0) {
                            sum += p.rttMs;
                            cnt++;
                        }
                    }
                    avgLatencyMs = cnt > 0 ? (sum / cnt) : 0;
                } catch (InterruptedException e) {
                    break;
                }
            }
        }, "HamSeda-Maint").start();
    }

    private void updatePeerRtt(String ip, int rtt) {
        for (PeerInfo p : peers.values()) {
            if (p.ip.equals(ip)) {
                p.rttMs = rtt;
            }
        }
    }

    public void addManualPeer(String ip) {
        String id = "manual-" + ip;
        peers.put(id, new PeerInfo(id, "دستی (" + ip + ")", ip, MODE_HOME, true));
    }

    public void setMediaProjection(MediaProjection projection) {
        this.mediaProjection = projection;
        if (currentMode == MODE_SPEAKER) {
            restartAudioRecord();
        }
    }

    public void setMode(int mode) {
        this.currentMode = mode;
        if (mode == MODE_MIC || mode == MODE_SPEAKER) {
            restartAudioRecord();
        } else {
            stopAudioRecord();
        }
        sendPresenceBeacon();
    }

    public int getMode() {
        return currentMode;
    }

    public void setLocalName(String name) {
        this.localName = name;
        sendPresenceBeacon();
    }

    public String getLocalName() {
        return localName;
    }

    public List<PeerInfo> getPeers() {
        List<PeerInfo> list = new ArrayList<>(peers.values());
        Collections.sort(list, (a, b) -> a.name.compareToIgnoreCase(b.name));
        return list;
    }

    public int getPeerCount() {
        return peers.size();
    }

    public int getAvgLatencyMs() {
        return avgLatencyMs;
    }

    public long getKbps() {
        return (bytesPerSec * 8) / 1000;
    }

    public float getLastAudioLevel() {
        return lastAudioLevel;
    }

    public boolean isRunning() {
        return running;
    }

    public synchronized void stop() {
        running = false;
        stopAudioRecord();
        try {
            if (audioTrack != null) {
                audioTrack.stop();
                audioTrack.release();
                audioTrack = null;
            }
            if (audioSocket != null) audioSocket.close();
            if (discoverySocket != null) discoverySocket.close();
            if (multicastLock != null && multicastLock.isHeld()) multicastLock.release();
            if (nsdManager != null) {
                if (nsdRegListener != null) nsdManager.unregisterService(nsdRegListener);
                if (nsdDiscListener != null) nsdManager.stopServiceDiscovery(nsdDiscListener);
            }
        } catch (Exception ignored) {
        }
        torchController.release();
    }
}
