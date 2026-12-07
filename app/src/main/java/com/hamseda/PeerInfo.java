package com.hamseda;

public class PeerInfo {
    public final String id;
    public String name;
    public String ip;
    public int role;
    public boolean torchSync;
    public long lastSeenMs;
    public int rttMs;

    public PeerInfo(String id, String name, String ip, int role, boolean torchSync) {
        this.id = id;
        this.name = name;
        this.ip = ip;
        this.role = role;
        this.torchSync = torchSync;
        this.lastSeenMs = System.currentTimeMillis();
        this.rttMs = -1;
    }

    public String getRoleLabel() {
        switch (role) {
            case Engine.MODE_MIC: return "میکروفون";
            case Engine.MODE_SPEAKER: return "صدای سیستم";
            case Engine.MODE_SHARE: return "همرسان";
            default: return "شنونده";
        }
    }
}
